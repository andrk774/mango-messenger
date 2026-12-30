package com.mango.backend.storage

import com.mango.backend.common.Antivirus
import com.mango.backend.common.AppException

import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

/** Результат записи: сколько байт пришло, их хеш и начало файла для проверки типа. */
class StoredBlob(
    val sizeBytes: Long,
    val sha256Hex: String,
    val head: ByteArray,
)

/** Поток оказался длиннее допустимого. Ничего не сохранено. */
class BlobTooLargeException(val limit: Long) : RuntimeException("Файл больше $limit байт")

/**
 * Хранилище содержимого вложений.
 *
 * Интерфейс намеренно минимален: запись потока с ограничением размера,
 * чтение, удаление. Этого достаточно и для каталога на диске, и для
 * S3-совместимого хранилища (ADR-0019) — переход меняет реализацию,
 * но не сервис и не клиентов.
 *
 * Все методы блокирующие и вызываются на диспетчере ввода-вывода.
 */
interface BlobStorage {

    /**
     * Сохраняет поток под ключом.
     *
     * Запись атомарна: читатель видит либо прежнее содержимое, либо
     * новое целиком, но не половину файла. Если поток длиннее
     * [maxBytes], ничего не сохраняется и бросается [BlobTooLargeException].
     */
    fun write(key: String, input: InputStream, maxBytes: Long): StoredBlob

    /** Проверка заявки до перемещения файла под рабочее имя. */
    fun writeValidated(
        key: String, input: InputStream, maxBytes: Long, validate: (StoredBlob) -> Unit,
    ): StoredBlob

    /** Проверяет содержимое до выдачи первого байта и возвращает тот же открытый объект. */
    fun openVerified(key: String, sizeBytes: Long, checksum: String?): InputStream?

    /** Поток содержимого или `null`, если объекта нет. Закрывает вызывающий. */
    fun open(key: String): InputStream?

    fun delete(key: String)
}

/**
 * Хранилище в каталоге на диске.
 *
 * Подходит для одного экземпляра сервера и для разработки. При
 * нескольких экземплярах каталог должен быть общим томом, а лучше —
 * заменён на S3-совместимую реализацию.
 */
class FileSystemBlobStorage @JvmOverloads constructor(
    private val root: Path,
    private val scan: (InputStream, Long) -> Unit = Antivirus::scan,
) : BlobStorage {

    internal val uploads = TusStaging(root.resolve(".tus"))

    init {
        Files.createDirectories(root)
    }

    override fun write(key: String, input: InputStream, maxBytes: Long): StoredBlob =
        writeValidated(key, input, maxBytes) {}

    override fun writeValidated(
        key: String, input: InputStream, maxBytes: Long, validate: (StoredBlob) -> Unit,
    ): StoredBlob {
        val target = resolve(key)
        Files.createDirectories(target.parent)

        // Временный файл рядом с целевым: перемещение в пределах одного
        // каталога атомарно, и наполовину записанный файл никогда не
        // окажется под рабочим именем.
        val temp = target.resolveSibling(".${target.fileName}.${UUID.randomUUID()}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val head = ByteArray(HEAD_SIZE)
        var headLength = 0
        var total = 0L

        try {
            Files.newOutputStream(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    // Проверка на каждом блоке, а не после чтения: иначе
                    // клиент, объявивший килобайт, мог бы залить гигабайт
                    // и занять диск до того, как размер был бы проверен.
                    if (total > maxBytes) throw BlobTooLargeException(maxBytes)
                    if (headLength < HEAD_SIZE) {
                        val take = minOf(read, HEAD_SIZE - headLength)
                        System.arraycopy(buffer, 0, head, headLength, take)
                        headLength += take
                    }
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                }
            }
            val stored = StoredBlob(total, HexFormat.of().formatHex(digest.digest()), head.copyOf(headLength))
            validate(stored)
            // Private .part file is quarantined until the scanner explicitly
            // accepts it. An error never replaces a previously published blob.
            Files.newInputStream(temp).use { scan(it, total) }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return stored
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun openVerified(key: String, sizeBytes: Long, checksum: String?): InputStream? {
        val path = resolve(key)
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        val channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        try {
            val stream = Channels.newInputStream(channel)
            fun mismatch(): Nothing = throw AppException.Unavailable(
                "Содержимое файла изменилось. Попросите отправителя загрузить его заново.",
            )
            if (channel.size() != sizeBytes) mismatch()
            if (checksum == null) {
                // Legacy uploads have no digest to compare. Require a fresh scan
                // every time. Never backfill a digest without a trusted source.
                scan(stream, sizeBytes)
            } else {
                val hash = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BUFFER_SIZE)
                var left = sizeBytes
                while (left > 0) {
                    val count = stream.read(buffer, 0, minOf(left, BUFFER_SIZE.toLong()).toInt())
                    if (count < 1) mismatch()
                    hash.update(buffer, 0, count)
                    left -= count
                }
                if (!HexFormat.of().formatHex(hash.digest()).equals(checksum, ignoreCase = true)) mismatch()
            }
            if (channel.size() != sizeBytes) mismatch()
            // The store only writes via atomic replacement. Reopening the path
            // after digest verification would allow switching versions here.
            channel.position(0)
            return stream
        } catch (failure: Throwable) {
            channel.close()
            throw failure
        }
    }

    override fun open(key: String): InputStream? {
        val path = resolve(key)
        return if (Files.isRegularFile(path)) Files.newInputStream(path) else null
    }

    override fun delete(key: String) {
        Files.deleteIfExists(resolve(key))
    }

    /**
     * Ключ → путь внутри корня.
     *
     * Ключи формирует сервер, но проверка всё равно строгая: ошибка
     * в формировании ключа не должна превращаться в запись за пределы
     * каталога хранилища.
     */
    private fun resolve(key: String): Path {
        require(KEY_PATTERN.matches(key) && ".." !in key) { "Недопустимый ключ хранилища" }
        val path = root.resolve(key).normalize()
        require(path.startsWith(root.normalize())) { "Ключ выходит за пределы хранилища" }
        return path
    }

    private companion object {
        const val HEAD_SIZE = 64
        const val BUFFER_SIZE = 64 * 1024
        val KEY_PATTERN = Regex("^[a-z0-9]+(/[a-z0-9-]+)+$")
    }
}
