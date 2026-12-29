@file:kotlinx.serialization.UseSerializers(com.mango.backend.common.UuidSerializer::class)
package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.UUID

@Serializable
private data class FolderInput(
    val title: String,
    val rule: String = "manual",
    val include: List<UUID> = emptyList(),
    val exclude: List<UUID> = emptyList(),
    val version: Int = 0,
)

private fun RoutingContext.folderId() =
    call.parameters["id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: throw AppException.BadRequest("Некорректный идентификатор")

private fun folderTitle(input: String, max: Int): String {
    val title = input.trim()
    if (title.length !in 1..max || input.any {
            it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069'
        })
        throw AppException.BadRequest("Введите название длиной от 1 до $max символов")
    return title
}

fun Route.chatFolderRoutes(db: Database) {
    // Personal rules are scoped to the caller and never sent to conversation members.
    authenticate(JWT_AUTH) {
        get("/v1/chat-folders") {
            val user = callerIdentity().userId
            val rows = db.readOnly { c ->
                c.query("""
                    SELECT f.id,f.title,f.rule,f.version,
                        COALESCE(json_agg(o.conversation_id) FILTER (WHERE o.included AND m.user_id IS NOT NULL),'[]')::text AS inc,
                        COALESCE(json_agg(o.conversation_id) FILTER (WHERE NOT o.included AND m.user_id IS NOT NULL),'[]')::text AS exc
                    FROM chat_folders f
                    LEFT JOIN chat_folder_overrides o ON f.id=o.folder_id AND f.owner_id=o.owner_id
                    LEFT JOIN conversation_members m ON m.conversation_id=o.conversation_id AND m.user_id=f.owner_id AND m.left_at IS NULL
                    WHERE f.owner_id=? GROUP BY f.id ORDER BY f.created_at,f.id
                """.trimIndent(),user) { rs ->
                    buildJsonObject {
                        put("id",rs.getString("id")); put("title",rs.getString("title"))
                        put("rule",rs.getString("rule")); put("version",rs.getInt("version"))
                        put("include",kotlinx.serialization.json.Json.parseToJsonElement(rs.getString("inc")))
                        put("exclude",kotlinx.serialization.json.Json.parseToJsonElement(rs.getString("exc")))
                    }
                }
            }
            call.respond(buildJsonObject { put("items", JsonArray(rows)) })
        }

        put("/v1/chat-folders/{id}") {
            val user = callerIdentity().userId
            val id = folderId()
            val input = call.receive<FolderInput>()
            val title = folderTitle(input.title,40)
            val ids = input.include + input.exclude
            if (input.rule !in setOf("manual","groups","direct","favourites","unread") ||
                ids.size > 500 || ids.distinct().size != ids.size || input.version < 0)
                throw AppException.BadRequest("Проверьте правила папки")
            try {
                db.transaction { c ->
                    c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE",user) { it.uuid("id") }
                    if (input.version == 0) {
                        if (c.queryOne("SELECT count(*) FROM chat_folders WHERE owner_id=?",user){it.getInt(1)}!! >= 20)
                            throw AppException.BadRequest("Можно создать до 20 папок")
                        c.update("INSERT INTO chat_folders(id,owner_id,title,rule) VALUES(?,?,?,?)",id,user,title,input.rule)
                    } else {
                        if (c.update("UPDATE chat_folders SET title=?,rule=?,version=version+1 WHERE id=? AND owner_id=? AND version=?",
                                title,input.rule,id,user,input.version) != 1)
                            throw AppException.Conflict("Папка уже изменена. Откройте её заново")
                        c.update("DELETE FROM chat_folder_overrides WHERE folder_id=? AND owner_id=?",id,user)
                    }
                    if (ids.isNotEmpty()) {
                        val rows = c.update("""
                            INSERT INTO chat_folder_overrides(folder_id,owner_id,conversation_id,included)
                            SELECT ?,user_id,conversation_id,conversation_id = ANY(?::uuid[])
                            FROM conversation_members WHERE user_id=? AND left_at IS NULL AND conversation_id = ANY(?::uuid[])
                        """.trimIndent(),id,input.include.joinToString(",","{","}"),user,ids.joinToString(",","{","}"))
                        if (rows != ids.size) throw AppException.BadRequest("Один из чатов больше недоступен")
                    }
                }
            } catch (e: java.sql.SQLException) {
                if (e.isUniqueViolation()) throw AppException.Conflict("Папка уже существует")
                throw e
            }
            call.respond(buildJsonObject { put("version",input.version+1) })
        }

        delete("/v1/chat-folders/{id}") {
            val user = callerIdentity().userId
            val id = folderId()
            val version = call.request.queryParameters["version"]?.toIntOrNull()
                ?: throw AppException.BadRequest("Укажите версию папки")
            val count = db.transaction { c ->
                c.update("DELETE FROM chat_folders WHERE id=? AND owner_id=? AND version=?",id,user,version)
            }
            if (count != 1) throw AppException.Conflict("Папка изменилась. Обновите список")
            call.respond(buildJsonObject { put("deleted",true) })
        }
    }
}
