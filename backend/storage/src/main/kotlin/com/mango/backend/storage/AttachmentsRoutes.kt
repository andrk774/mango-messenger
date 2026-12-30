package com.mango.backend.storage

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.AppException
import com.mango.backend.common.toUuidOrNull
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.contentLength
import io.ktor.server.request.receive
import io.ktor.server.request.receiveStream
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.UUID

/**
 * Заголовок `Content-Disposition` с именем файла (RFC 6266).
 *
 * Имя дублируется: ASCII-вариант для старых клиентов и `filename*`
 * в UTF-8 — иначе кириллическое имя превращается в нечитаемое.
 * Имя уже очищено от кавычек и управляющих символов при сохранении.
 */
internal fun contentDisposition(type: String, fileName: String): String {
    val ascii = fileName.map { if (it.code in 0x20..0x7E && it != '\\') it else '_' }.joinToString("")
    val encoded = URLEncoder.encode(fileName, Charsets.UTF_8).replace("+", "%20")
    return "$type; filename=\"$ascii\"; filename*=UTF-8''$encoded"
}

private fun RoutingContext.pathId(): UUID =
    call.parameters["attachmentId"]?.toUuidOrNull()
        ?: throw AppException.BadRequest("Некорректный идентификатор вложения")

// Обе ссылки содержат ровно один срок действия и одну подпись в формате UrlSigner.
private val epochSeconds = Regex("[1-9][0-9]{0,16}")
private val urlSignature = Regex("[A-Za-z0-9_-]{43}")

private fun RoutingContext.signedParams(): Pair<Long, String> {
    val query = call.request.queryParameters
    val expires = query.getAll("expires")?.singleOrNull()?.takeIf(epochSeconds::matches)
        ?.toLongOrNull()?.takeIf { it <= java.time.Instant.MAX.epochSecond }
    val signature = query.getAll("signature")?.singleOrNull()?.takeIf(urlSignature::matches)
    if (expires == null || signature == null) {
        throw AppException.Forbidden("Ссылка недействительна или истекла")
    }
    return expires to signature
}

private const val TUS = "1.0.0"

private suspend fun RoutingContext.checkTus(): Boolean {
    call.response.header("Tus-Resumable", TUS)
    call.response.header(HttpHeaders.CacheControl, "no-store")
    if (call.request.headers.getAll("Tus-Resumable")?.singleOrNull() != TUS) {
        call.response.header("Tus-Version", TUS)
        call.respond(HttpStatusCode.PreconditionFailed)
        return false
    }
    return true
}

fun Route.attachmentsRoutes(service: AttachmentService) {

    route("/v1/attachments") {

        authenticate(JWT_AUTH) {
            post("/upload-ticket") {
                val caller = callerIdentity()
                val result = service.createTicket(caller.userId, call.receive<UploadTicketRequest>())
                call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.OK, result.response)
            }

            get("/{attachmentId}/url") {
                val caller = callerIdentity()
                call.respond(service.downloadUrl(caller.userId, pathId()))
            }
        }

        // Содержимое — по подписанной ссылке, без токена (см. AttachmentService.upload).
        // The signed upload ticket creates the resource (no anonymous tus creation route).
        head("/{attachmentId}/content") {
            if (!checkTus()) return@head
            val (expires, signature) = signedParams()
            val position = service.resumable(pathId(), expires, signature)
            call.response.header("Upload-Length", position.length.toString())
            call.response.header("Upload-Offset", position.offset.toString())
            call.respond(HttpStatusCode.NoContent)
        }

        patch("/{attachmentId}/content") {
            if (!checkTus()) return@patch
            val (expires, signature) = signedParams()
            if (call.request.headers.getAll(HttpHeaders.ContentType)?.singleOrNull() != "application/offset+octet-stream") {
                throw AppException.UnsupportedMediaType("Ожидается application/offset+octet-stream")
            }
            val offset = call.request.headers.getAll("Upload-Offset")?.singleOrNull()
                ?.takeIf { it.matches(Regex("[0-9]{1,19}")) }?.toLongOrNull()
                ?: throw AppException.BadRequest("Неверное смещение загрузки")
            val position = call.receiveStream().use { body ->
                service.resumable(pathId(), expires, signature, offset, call.request.contentLength(), body)
            }
            call.response.header("Upload-Offset", position.offset.toString())
            call.respond(HttpStatusCode.NoContent)
        }

        put("/{attachmentId}/content") {
            val (expires, signature) = signedParams()
            call.receiveStream().use { body ->
                service.upload(pathId(), expires, signature, call.request.contentLength(), body)
            }
            call.respond(HttpStatusCode.NoContent)
        }

        get("/{attachmentId}/content") {
            val (expires, signature) = signedParams()
            val file = service.open(pathId(), expires, signature)
            val record = file.record

            // Картинки показываются в приложении, всё остальное — только
            // скачивание: браузер не должен ничего открывать сам.
            call.response.header(
                HttpHeaders.ContentDisposition,
                contentDisposition(if (file.inline) "inline" else "attachment", record.fileName),
            )
            // Даже если файл откроют в браузере, он не сможет выполнить
            // скрипт и обратиться к API от имени пользователя.
            call.response.header("Content-Security-Policy", "default-src 'none'; sandbox")
            call.response.header(HttpHeaders.CacheControl, "private, max-age=300")

            // Поток закрывается внутри записи: тело пишется ПОСЛЕ возврата
            // из respondOutputStream, и закрытый снаружи поток дал бы
            // пустой ответ с ненулевой длиной.
            call.respondOutputStream(
                contentType = ContentType.parse(record.mimeType),
                status = HttpStatusCode.OK,
                contentLength = record.sizeBytes,
            ) {
                withContext(Dispatchers.IO) {
                    file.content.use { input -> input.copyTo(this@respondOutputStream) }
                }
            }
        }
    }
}
