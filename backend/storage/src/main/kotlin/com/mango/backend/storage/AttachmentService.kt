package com.mango.backend.storage
import com.mango.backend.common.hasE2eeSchema

import com.mango.backend.common.AppException
import com.mango.backend.common.Database
import com.mango.backend.common.TimeSource
import com.mango.backend.common.validate
import com.mango.backend.common.queryOne
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.InputStream
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Результат выдачи разрешения: создано ли оно сейчас. */
data class TicketResult(val response: UploadTicketResponse, val created: Boolean)

/** Файл, готовый к отдаче. Поток закрывает вызывающий. */
class DownloadableFile(
    val record: AttachmentRecord,
    val inline: Boolean,
    val content: InputStream,
)

/**
 * Вложения: от разрешения на загрузку до выдачи файла.
 *
 * ## Жизненный цикл
 *
 * 1. Клиент запрашивает разрешение, заявляя тип, размер и SHA-256.
 *    Сервер проверяет тип по белому списку, размер по пределам и
 *    участие в чате. Создаётся запись `PENDING`.
 * 2. Клиент отправляет содержимое по подписанной ссылке. Сервер
 *    принимает не больше заявленного, сверяет размер, хеш и сигнатуру
 *    содержимого с заявленным типом. Совпало — `CLEAN`, нет — файл
 *    удаляется.
 * 3. Клиент отправляет сообщение со ссылкой на вложение; привязка
 *    происходит в транзакции отправки (модуль `messaging`).
 * 4. Получатель запрашивает временную ссылку на скачивание; права
 *    проверяются в этот момент.
 */
class AttachmentService(
    private val database: Database,
    private val repository: AttachmentsRepository,
    private val storage: BlobStorage,
    private val signer: UrlSigner,
    private val time: TimeSource,
    private val maxFileBytes: Long,
) {
    private val log = LoggerFactory.getLogger(AttachmentService::class.java)

    private fun requireLegacyUploadAllowed(connection: java.sql.Connection, conversationId: UUID) {
        if (!connection.hasE2eeSchema()) return
        if (connection.queryOne("SELECT conversation_id FROM e2ee_groups WHERE conversation_id=?", conversationId) { it.getObject("conversation_id") } != null)
            throw AppException.Conflict("Для вложений этого чата требуется сквозное шифрование; обновите приложение")
    }

    suspend fun createTicket(userId: UUID, request: UploadTicketRequest): TicketResult {
        val mimeType = AttachmentPolicy.normalize(request.mimeType)
        val rule = AttachmentPolicy.ruleFor(mimeType)
            ?: throw AppException.UnsupportedMediaType("Тип файла $mimeType не поддерживается")
        val limit = minOf(rule.maxBytes ?: maxFileBytes, maxFileBytes)
        if (request.sizeBytes > limit) {
            throw AppException.PayloadTooLarge("Файл больше допустимых ${limit / (1024 * 1024)} МБ")
        }
        val checksum = request.checksumSha256.lowercase()
        if (request.fileName.substringAfterLast('/').substringAfterLast('\\').length > MAX_FILE_NAME) {
            throw AppException.Validation(mapOf("fileName" to "Имя файла должно содержать не больше 255 символов"))
        }
        val fileName = sanitizeFileName(request.fileName)

        validate {
            check(request.sizeBytes > 0, "sizeBytes", "Пустой файл")
            check(SHA256_PATTERN.matches(checksum), "checksumSha256", "Ожидается SHA-256 в шестнадцатеричном виде")
            request.width?.let { check(it in 1..MAX_DIMENSION, "width", "Недопустимая ширина") }
            request.height?.let { check(it in 1..MAX_DIMENSION, "height", "Недопустимая высота") }
            request.durationMs?.let { check(it >= 0, "durationMs", "Недопустимая длительность") }
        }

        val now = time.now()

        return database.transaction { connection ->
            if (!repository.isMember(connection, request.conversationId, userId)) {
                throw AppException.Forbidden("Чат недоступен")
            }
            // Serialize ticket issuance with E2EE activation. A pending plaintext
            // upload must finish/cancel before a conversation changes protocol.
            connection.queryOne("SELECT id FROM conversations WHERE id=? FOR UPDATE", request.conversationId) { it.getObject("id") }
            requireLegacyUploadAllowed(connection, request.conversationId)

            val existing = repository.find(connection, request.attachmentId)
            if (existing != null) {
                return@transaction TicketResult(repeatTicket(existing, userId, request, mimeType, checksum, now), created = false)
            }

            // Предел висящих разрешений: без него можно бесплатно занять
            // место в хранилище, запрашивая разрешения и не отправляя сообщений.
            // Квота общая для всех чатов владельца. Блокировка охватывает подсчёт
            // и вставку разрешения, при передаче файла она уже снята.
            connection.queryOne("SELECT id FROM users WHERE id=? FOR NO KEY UPDATE", userId) { it.getObject("id") }
                ?: throw AppException.Forbidden("Вложение недоступно")
            val pending = repository.pendingCount(connection, userId, now.minus(PENDING_WINDOW))
            if (pending >= MAX_PENDING) {
                throw AppException.RateLimited(retryAfterSeconds = PENDING_WINDOW.seconds)
            }

            val inserted = repository.insertPending(
                connection = connection,
                id = request.attachmentId,
                ownerId = userId,
                conversationId = request.conversationId,
                storageKey = storageKeyOf(request.attachmentId),
                mimeType = mimeType,
                sizeBytes = request.sizeBytes,
                fileName = fileName,
                width = request.width,
                height = request.height,
                durationMs = request.durationMs,
                checksumSha256 = checksum,
                now = now,
            )
            if (!inserted) {
                // Одновременный запрос с тем же идентификатором успел первым.
                val raced = repository.find(connection, request.attachmentId)
                    ?: throw AppException.Internal("Вложение не создано и не найдено")
                return@transaction TicketResult(repeatTicket(raced, userId, request, mimeType, checksum, now), created = false)
            }
            TicketResult(uploadTicket(request.attachmentId, uploaded = false, now), created = true)
        }
    }

    /**
     * Приём содержимого по подписанной ссылке.
     *
     * Аутентификация — подписью ссылки, а не токеном: при переходе на
     * внешнее хранилище клиент будет отправлять файл туда, и токен
     * нашего API там бы не помог. Поведение клиента одинаково в обоих случаях.
     */
    suspend fun upload(
        attachmentId: UUID,
        expires: Long,
        signature: String,
        declaredLength: Long?,
        content: InputStream,
    ) {
        val staging = (storage as? FileSystemBlobStorage)?.uploads
        if (staging == null) {
            val record = uploadRecord(attachmentId, expires, signature)
            if (record.scanStatus != "CLEAN") publish(record, declaredLength, content)
            return
        }
        staging.locked(attachmentId, time.now()) {
            val record = uploadRecord(attachmentId, expires, signature)
            if (record.scanStatus != "CLEAN") publish(record, declaredLength, content)
            staging.discard(attachmentId)
        }
    }

    internal suspend fun resumable(
        id: UUID, expires: Long, signature: String, expected: Long? = null,
        declaredLength: Long? = null, body: InputStream? = null,
    ): UploadPosition {
        val staging = (storage as? FileSystemBlobStorage)?.uploads
            ?: throw AppException.Unavailable("Возобновляемые загрузки недоступны")
        return staging.locked(id, time.now()) {
            val record = uploadRecord(id, expires, signature)
            val length = record.sizeBytes
            val complete = record.scanStatus == "CLEAN"
            val offset = if (complete) length else staging.offset(id, length, time.now())
            if (body == null) return@locked UploadPosition(offset, length)
            if (offset != expected || complete) throw AppException.Conflict("Смещение загрузки изменилось")
            val next = staging.append(id, offset, length, declaredLength, body, time.now())
            if (next == length) {
                try {
                    staging.read(id).use { publish(record, length, it) }
                } finally {
                    staging.discard(id)
                }
            }
            UploadPosition(next, length)
        }
    }

    private suspend fun uploadRecord(attachmentId: UUID, expires: Long, signature: String): AttachmentRecord {
        val now = time.now()
        if (!signer.verify(UrlSigner.UPLOAD, attachmentId, expires, signature, now)) {
            throw AppException.Forbidden("Ссылка недействительна или истекла")
        }

        val record = database.readOnly { connection ->
            val item = repository.find(connection, attachmentId)
                ?: throw AppException.Forbidden("Ссылка недействительна или истекла")
            requireUploadMembership(connection, item)
            item
        }
        when {
            record.deletedAt != null -> throw AppException.Forbidden("Вложение удалено")
            // Повтор после потерянного ответа: файл уже принят.
            record.scanStatus == "CLEAN" -> return record
            record.scanStatus == "REJECTED" ->
                throw AppException.Conflict("Файл отклонён проверкой; запросите новое разрешение")
        }
        if (record.sizeBytes !in 1..maxFileBytes) throw AppException.PayloadTooLarge("Файл больше допустимого")
        record.conversationId?.let { conversation -> database.readOnly { requireLegacyUploadAllowed(it, conversation) } }
        return record
    }

    private fun requireUploadMembership(connection: java.sql.Connection, item: AttachmentRecord) {
        val chat = item.conversationId
        if (chat == null || !repository.isMember(connection, chat, item.ownerId)) {
            throw AppException.Forbidden("Вложение недоступно")
        }
    }

    private suspend fun publish(record: AttachmentRecord, declaredLength: Long?, content: InputStream) {
        val now = time.now()
        val attachmentId = record.id
        if (declaredLength != null && declaredLength > record.sizeBytes) {
            throw AppException.PayloadTooLarge("Размер больше заявленного")
        }

        try {
            withContext(Dispatchers.IO) {
                storage.writeValidated(record.storageKey, content, record.sizeBytes) { stored ->
                    // Validate this upload's private temporary file. A racing
                    // invalid retry must never replace or delete an accepted copy.
                    if (stored.sizeBytes != record.sizeBytes) {
                        throw AppException.BadRequest("Получено ${stored.sizeBytes} байт из ${record.sizeBytes}")
                    }
                    if (stored.sha256Hex != record.checksumSha256) {
                        throw AppException.BadRequest("Контрольная сумма не совпадает")
                    }
                    if (AttachmentPolicy.ruleFor(record.mimeType)?.matches?.invoke(stored.head) != true) {
                        throw AppException.UnsupportedMediaType("Содержимое файла не соответствует типу ${record.mimeType}")
                    }
                }
            }
        } catch (_: BlobTooLargeException) {
            throw AppException.PayloadTooLarge("Размер больше заявленного")
        } catch (e: AppException.UnsupportedMediaType) {
            database.transaction { repository.markRejected(it, attachmentId) }
            log.warn("Attachment rejected by content policy")
            throw e
        }

        database.transaction { connection ->
            // Пользователь мог выйти из чата за время передачи и проверки файла.
            requireUploadMembership(connection, record)
            if (repository.markClean(connection, attachmentId, now) != 1) {
                val status = repository.find(connection, attachmentId)
                if (status?.scanStatus != "CLEAN" || status.deletedAt != null) {
                    throw AppException.Conflict("Загрузка больше недоступна")
                }
            }
        }
    }

    /** Временная ссылка на скачивание. Права проверяются здесь, а не при скачивании. */
    suspend fun downloadUrl(userId: UUID, attachmentId: UUID): DownloadUrlResponse {
        val now = time.now()
        val record = database.readOnly { connection ->
            if (!repository.canRead(connection, attachmentId, userId)) {
                throw AppException.Forbidden("Вложение недоступно")
            }
            repository.find(connection, attachmentId)
        } ?: throw AppException.Forbidden("Вложение недоступно")

        if (record.scanStatus != "CLEAN") {
            throw AppException.Conflict("Файл ещё не загружен или не прошёл проверку")
        }

        val expiresAt = now.plus(DOWNLOAD_TTL)
        val signature = signer.sign(UrlSigner.DOWNLOAD, attachmentId, expiresAt)
        return DownloadUrlResponse(
            url = "/v1/attachments/$attachmentId/content?expires=${expiresAt.epochSecond}&signature=$signature",
            expiresAt = expiresAt,
            mimeType = record.mimeType,
            sizeBytes = record.sizeBytes,
            fileName = record.fileName,
        )
    }

    /** Only readable, clean audio may be sent to the private transcription worker. */
    suspend fun audioForTranscription(userId:UUID,attachmentId:UUID): java.io.InputStream {
        val access=downloadUrl(userId,attachmentId)
        if(!access.mimeType.startsWith("audio/")) throw AppException.Validation(mapOf("audio" to "Нужно голосовое сообщение"))
        if(access.sizeBytes>20*1024*1024) throw AppException.Validation(mapOf("audio" to "Для расшифровки файл должен быть не больше 20 МБ"))
        val record = database.readOnly { repository.find(it, attachmentId) }
        if (record == null || record.scanStatus != "CLEAN" || record.deletedAt != null) {
            throw AppException.Forbidden("Вложение недоступно")
        }
        return verifiedContent(record)
    }

    suspend fun open(attachmentId: UUID, expires: Long, signature: String): DownloadableFile {
        if (!signer.verify(UrlSigner.DOWNLOAD, attachmentId, expires, signature, time.now())) {
            throw AppException.Forbidden("Ссылка недействительна или истекла")
        }
        val record = database.readOnly { repository.find(it, attachmentId) }
        if (record == null || record.deletedAt != null || record.scanStatus != "CLEAN") {
            throw AppException.Forbidden("Вложение недоступно")
        }
        val stream = verifiedContent(record)
        return DownloadableFile(
            record = record,
            inline = AttachmentPolicy.ruleFor(record.mimeType)?.inline ?: false,
            content = stream,
        )
    }

    // ─────────────────────────── внутреннее ───────────────────────────

    private fun repeatTicket(
        existing: AttachmentRecord,
        userId: UUID,
        request: UploadTicketRequest,
        mimeType: String,
        checksum: String,
        now: Instant,
    ): UploadTicketResponse {
        // Чужой идентификатор: ответ не должен подтверждать, что
        // такое вложение существует.
        if (existing.ownerId != userId) throw AppException.Forbidden("Вложение недоступно")
        val same = existing.conversationId == request.conversationId &&
            existing.mimeType == mimeType &&
            existing.sizeBytes == request.sizeBytes &&
            existing.checksumSha256 == checksum
        if (!same) {
            throw AppException.Conflict("Идентификатор уже использован для другого файла")
        }
        if (existing.scanStatus == "REJECTED") {
            throw AppException.Conflict("Файл отклонён проверкой; запросите новое разрешение")
        }
        return uploadTicket(existing.id, uploaded = existing.scanStatus == "CLEAN", now)
    }

    private fun uploadTicket(attachmentId: UUID, uploaded: Boolean, now: Instant): UploadTicketResponse {
        val expiresAt = now.plus(UPLOAD_TTL)
        val signature = signer.sign(UrlSigner.UPLOAD, attachmentId, expiresAt)
        return UploadTicketResponse(
            attachmentId = attachmentId,
            uploadUrl = "/v1/attachments/$attachmentId/content?expires=${expiresAt.epochSecond}&signature=$signature",
            expiresAt = expiresAt,
            uploaded = uploaded,
        )
    }

    private suspend fun verifiedContent(record: AttachmentRecord): InputStream =
        withContext(Dispatchers.IO) {
            storage.openVerified(record.storageKey, record.sizeBytes, record.checksumSha256)
        } ?: throw AppException.Unavailable("Файл отсутствует в хранилище")

    companion object {
        val UPLOAD_TTL: Duration = Duration.ofMinutes(15)
        val DOWNLOAD_TTL: Duration = Duration.ofMinutes(5)
        val PENDING_WINDOW: Duration = Duration.ofHours(24)
        const val MAX_PENDING = 50
        const val MAX_DIMENSION = 20_000
        private const val MAX_FILE_NAME = 255
        private val BIDI_CONTROLS = Regex("[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]")
        private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")

        fun storageKeyOf(id: UUID): String = "att/$id"

        /**
         * Имя файла — только для показа и для заголовка скачивания.
         *
         * Убираются пути, управляющие символы и кавычки: имя попадает
         * в `Content-Disposition`, и перевод строки в нём позволил бы
         * дописать в ответ произвольный заголовок.
         */
        fun sanitizeFileName(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\')
            val cleaned = base.filterNot { it.isISOControl() || it == '"' }.trim()
            val visible = BIDI_CONTROLS.replace(cleaned) { "[U+${it.value.single().code.toString(16).uppercase().padStart(4, '0')}]" }
            return (if (visible.length > MAX_FILE_NAME) {
                "…" + visible.takeLast(MAX_FILE_NAME - 1)
            } else visible).ifEmpty { "file" }
        }
    }
}
