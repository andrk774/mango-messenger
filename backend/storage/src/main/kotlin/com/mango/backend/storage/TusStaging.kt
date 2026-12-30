package com.mango.backend.storage

import com.mango.backend.common.AppException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal data class UploadPosition(val offset: Long, val length: Long)

/** Staged bytes never use a public storage key. All access, including PUT, shares these locks. */
internal class TusStaging(private val directory: Path) {
    private val nextSweep = AtomicLong(0)
    private val locks = Array(256) { Mutex() }
    private fun lock(id: UUID) = locks[id.hashCode() and 255]
    private fun path(id: UUID) = directory.resolve("$id.part")

    suspend fun <T> locked(id: UUID, now: Instant, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        sweep(now)
        lock(id).withLock { block() }
    }

    fun offset(id: UUID, length: Long, now: Instant): Long {
        val file = path(id)
        if (!Files.exists(file, NOFOLLOW_LINKS)) return 0
        check(Files.isRegularFile(file, NOFOLLOW_LINKS))
        val size = Files.size(file)
        // A crash after the last write but before validation cannot signal completion.
        if (size >= length || expired(file, now)) {
            discard(id)
            return 0
        }
        return size
    }

    fun append(id: UUID, offset: Long, total: Long, declared: Long?, body: InputStream, now: Instant): Long {
        val limit = minOf(total - offset, MAX_CHUNK)
        if (declared != null && declared > limit) throw AppException.PayloadTooLarge("Часть больше разрешённого размера")
        if (declared != null && declared < 0) throw AppException.BadRequest("Неверный размер части")
        Files.createDirectories(directory)
        require(Files.isDirectory(directory, NOFOLLOW_LINKS))
        val file = path(id)
        return FileChannel.open(file, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            if (channel.size() != offset) throw AppException.Conflict("Смещение загрузки изменилось")
            val modified = if (offset > 0) Files.getLastModifiedTime(file, NOFOLLOW_LINKS) else FileTime.from(now)
            channel.position(offset)
            val data = ByteArray(64 * 1024)
            var received = 0L
            try {
                while (true) {
                    val n = body.read(data)
                    if (n < 0) break
                    received += n
                    if (received > limit) throw AppException.PayloadTooLarge("Часть больше разрешённого размера")
                    val bytes = ByteBuffer.wrap(data, 0, n)
                    while (bytes.hasRemaining()) channel.write(bytes)
                }
                if (declared != null && received != declared) throw AppException.BadRequest("Часть получена не полностью")
                channel.force(false)
                Files.setLastModifiedTime(file, FileTime.from(now))
                offset + received
            } catch (failure: Throwable) {
                channel.truncate(offset)
                Files.setLastModifiedTime(file, modified)
                throw failure
            }
        }
    }

    fun read(id: UUID): InputStream = Files.newInputStream(path(id), READ, NOFOLLOW_LINKS)
    fun discard(id: UUID) { Files.deleteIfExists(path(id)) }

    private fun expired(file: Path, now: Instant) =
        !Files.getLastModifiedTime(file, NOFOLLOW_LINKS).toInstant().isAfter(now.minus(TTL))

    private fun sweep(now: Instant) {
        val previous = nextSweep.get()
        if (previous > now.epochSecond || !nextSweep.compareAndSet(previous, now.epochSecond + 900)) return
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return
        Files.newDirectoryStream(directory, "*.part").use { files ->
            for (file in files) {
                val id = runCatching { UUID.fromString(file.fileName.toString().removeSuffix(".part")) }.getOrNull() ?: continue
                if (file != path(id)) continue
                val guard = lock(id)
                if (guard.tryLock()) {
                    try {
                        if (Files.isRegularFile(file, NOFOLLOW_LINKS) && expired(file, now)) discard(id)
                    } finally { guard.unlock() }
                }
            }
        }
    }

    companion object {
        val TTL: Duration = Duration.ofHours(24)
        const val MAX_CHUNK = 4L * 1024 * 1024
    }
}
