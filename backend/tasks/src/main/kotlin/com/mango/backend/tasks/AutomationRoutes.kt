package com.mango.backend.tasks

import com.mango.backend.common.AppException
import com.mango.backend.common.Database
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID

/** Optional server-to-server inbox. The operator binds the key to ONE local task owner.
 * It grants no chat/history access and never accepts a destination user from the request.
 */
fun Route.automationTaskRoutes(service: TaskService, database: Database,
    key: String? = System.getenv("MANGO_FORMS_KEY"),
    owner: String? = System.getenv("MANGO_FORMS_OWNER_ID")) {
    if (key.isNullOrBlank() || owner.isNullOrBlank()) return
    require(key.length >= 32) { "MANGO_FORMS_KEY must contain at least 32 characters" }
    val ownerId = UUID.fromString(owner)
    post("/v1/automation/tasks") {
        val supplied = call.request.headers["Authorization"]?.removePrefix("Bearer ") ?: ""
        if (!MessageDigest.isEqual(key.toByteArray(), supplied.toByteArray())) {
            call.respond(HttpStatusCode.Forbidden, FormTaskError("FORBIDDEN", "Недействительный ключ интеграции"))
            return@post
        }
        val active = database.readOnly { connection ->
            connection.prepareStatement("SELECT 1 FROM users WHERE id=? AND deleted_at IS NULL").use {
                it.setObject(1, ownerId); it.executeQuery().use { rows -> rows.next() }
            }
        }
        if (!active) {
            call.respond(HttpStatusCode.Forbidden, FormTaskError("FORBIDDEN", "Получатель недоступен"))
            return@post
        }
        // Bound the stream itself, including requests without Content-Length.
        val channel = call.receiveChannel()
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = channel.readAvailable(buffer, 0, buffer.size)
            if (count < 0) break
            if (bytes.size() + count > 65536)
                throw AppException.BadRequest("Заявка превышает допустимый размер")
            bytes.write(buffer, 0, count)
        }
        val input = runCatching { Json.decodeFromString<FormTaskInput>(bytes.toString(Charsets.UTF_8)) }
            .getOrElse { throw AppException.BadRequest("Некорректный JSON заявки") }
        val submission = runCatching { UUID.fromString(input.submissionId) }.getOrNull()
            ?: throw AppException.BadRequest("Некорректный идентификатор заявки")
        if (input.title.length !in 1..200 || input.description.length > 8192)
            throw AppException.BadRequest("Слишком большая заявка")
        val id = UUID.nameUUIDFromBytes("mango-form:$ownerId:$submission".toByteArray())
        val result = service.create(ownerId, CreateTaskRequest(taskId = id,
            title = input.title, description = input.description, assigneeIds = listOf(ownerId)))
        // A retry may recover a lost response, but cannot silently change the original request.
        if (!result.created && (result.task.title != input.title.trim() || result.task.description != input.description.trim().takeIf { it.isNotEmpty() }))
            throw AppException.Conflict("Заявка уже обработана с другим содержимым")
        call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.OK,
            FormTaskReceipt(id.toString()))
    }
}

@Serializable data class FormTaskInput(val submissionId: String, val title: String, val description: String)
@Serializable data class FormTaskReceipt(val taskId: String)
@Serializable data class FormTaskError(val code: String, val message: String)
