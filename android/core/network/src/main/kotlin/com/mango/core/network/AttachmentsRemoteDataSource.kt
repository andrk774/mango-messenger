package com.mango.core.network

import com.mango.core.common.AppError
import com.mango.core.common.Outcome
import com.mango.core.network.api.AttachmentsApi
import com.mango.core.network.api.BlobTransferApi
import com.mango.core.network.dto.DownloadUrlDto
import com.mango.core.network.dto.UploadTicketDto
import com.mango.core.network.dto.UploadTicketRequestDto
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import retrofit2.Response
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AttachmentsRemoteDataSource @Inject constructor(
    private val api: AttachmentsApi,
    private val transfer: BlobTransferApi,
) {

    suspend fun uploadTicket(request: UploadTicketRequestDto): Outcome<UploadTicketDto> =
        apiCall { api.uploadTicket(request) }

    suspend fun downloadUrl(attachmentId: String): Outcome<DownloadUrlDto> =
        apiCall { api.downloadUrl(attachmentId) }

    /**
     * Отправка файла по ссылке из разрешения.
     *
     * Отказ 403 на этом шаге означает истёкшую ссылку (загрузка шла
     * дольше срока её действия), а не отсутствие прав: права проверены
     * при выдаче разрешения. Поэтому он переводится в повторяемую
     * ошибку — следующая попытка возьмёт новое разрешение.
     */
    suspend fun upload(
        url: String,
        file: File,
        mimeType: String,
        onProgress: (Float) -> Unit = {},
    ): Outcome<Unit> {
        val result = apiCall {
            val total = file.length()
            if (total > CHUNK && url.startsWith("/v1/attachments/")) {
                val resumed = uploadInParts(url, file, total, onProgress)
                if (resumed != null) return@apiCall resumed
            }
            transfer.upload(url, ProgressFileBody(file, mimeType.toMediaTypeOrNull(), onProgress))
        }
        return when (result) {
            is Outcome.Failure ->
                if (result.error == AppError.Forbidden) Outcome.Failure(AppError.Timeout()) else result
            is Outcome.Success -> result
        }
    }

    /**
     * The outbox obtains a fresh signed URL on every retry. Only the server decides the
     * committed offset. Never downgrade a failed PATCH, an expired grant, or a bad offset to PUT.
     */
    private suspend fun uploadInParts(
        url: String, file: File, total: Long, onProgress: (Float) -> Unit,
    ): Response<Unit>? {
        val head = transfer.uploadPosition(url)
        if (head.code() in listOf(404, 405, 501) ||
            (head.isSuccessful && head.headers()["Tus-Resumable"] == null)) {
            head.errorBody()?.close()
            return null
        }
        if (!head.isSuccessful) return Response.error(checkNotNull(head.errorBody()), head.raw())
        val headers = head.headers()
        if (headers["Tus-Resumable"] != "1.0.0" || headers["Upload-Length"]?.toLongOrNull() != total) {
            throw IOException("Сервер вернул неверную длину загрузки")
        }
        var offset = headers["Upload-Offset"]?.toLongOrNull()?.takeIf { it in 0..total }
            ?: throw IOException("Сервер вернул неверное смещение")
        while (offset < total) {
            val length = minOf(CHUNK, total - offset)
            val part = ProgressFileBody(file, "application/offset+octet-stream".toMediaTypeOrNull(),
                onProgress, offset, length)
            val response = transfer.append(url, offset, part)
            // A simultaneous retry already moved the cursor. Recheck HEAD with a fresh ticket.
            if (response.code() == 409) {
                response.errorBody()?.close()
                throw IOException("Смещение загрузки изменилось")
            }
            if (!response.isSuccessful) return response
            if (response.code() != 204 || response.headers()["Tus-Resumable"] != "1.0.0" ||
                response.headers()["Upload-Offset"]?.toLongOrNull() != offset + length) {
                throw IOException("Сервер не подтвердил получение части")
            }
            offset += length
        }
        return Response.success(Unit)
    }

    private companion object { const val CHUNK = 1024L * 1024 }

    /** Скачивание в файл. Пишется во временный, затем переименовывается. */
    suspend fun download(url: String, target: File): Outcome<File> =
        apiCall { transfer.download(url) }.let { outcome ->
            when (outcome) {
                is Outcome.Failure -> outcome
                is Outcome.Success -> try {
                    target.parentFile?.mkdirs()
                    val temp = File(target.parentFile, "${target.name}.part")
                    outcome.value.byteStream().use { input ->
                        temp.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (!temp.renameTo(target)) throw IOException("не удалось сохранить файл")
                    Outcome.Success(target)
                } catch (e: IOException) {
                    Outcome.Failure(AppError.Network(e))
                }
            }
        }
}

/**
 * Тело запроса из файла с отчётом о прогрессе.
 *
 * Файл читается потоком: большое видео не должно целиком попадать
 * в память. Прогресс сообщается не чаще чем раз в процент, иначе
 * запись в базу на каждый блок замедлила бы саму передачу.
 */
private class ProgressFileBody(
    private val file: File,
    private val mediaType: MediaType?,
    private val onProgress: (Float) -> Unit,
    private val start: Long = 0L,
    private val length: Long = file.length(),
) : RequestBody() {

    override fun contentType(): MediaType? = mediaType

    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        val total = file.length().coerceAtLeast(1)
        var sent = start
        var lastReported = -1
        file.inputStream().use { input ->
            input.channel.position(start)
            val source = input.source()
            while (sent < start + length) {
                val read = source.read(sink.buffer, minOf(SEGMENT, start + length - sent))
                if (read == -1L) throw IOException("Файл изменён во время передачи")
                sink.flush()
                sent += read
                val percent = (sent * 100 / total).toInt()
                if (percent != lastReported) {
                    lastReported = percent
                    onProgress(sent.toFloat() / total)
                }
            }
        }
    }

    private companion object {
        const val SEGMENT = 64L * 1024
    }
}
