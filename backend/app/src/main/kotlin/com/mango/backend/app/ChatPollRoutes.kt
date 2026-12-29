package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import com.mango.backend.messaging.MessagingRepository
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.sql.Connection
import java.util.UUID

fun Route.chatPollRoutes(db: Database) {
    val repository = MessagingRepository()
    fun access(c: Connection, chat: UUID, user: UUID, writing: Boolean) {
        val suffix = if (writing) " FOR UPDATE" else ""
        if (c.isBlocked(user) ||
            c.queryOne("SELECT type FROM conversations WHERE id=?" + suffix, chat) { it.getString(1) } != "GROUP" ||
            repository.membership(c, chat, user) == null) throw AppException.Forbidden()
        repository.requireLegacyWritesAllowed(c, chat)
    }
    authenticate(JWT_AUTH) {
        route("/v1/conversations/{id}/polls") {
            get {
                val user=callerIdentity().userId
                val chat=call.parameters["id"]?.toUuidOrNull() ?: throw AppException.BadRequest("Чат")
                val items=db.readOnly {c->
                    access(c,chat,user,false)
                    c.query("""SELECT p.id,p.question,p.choices::text,
                        (SELECT jsonb_object_agg(choice,n) FROM (SELECT choice,count(*) n FROM chat_votes WHERE poll_id=p.id GROUP BY choice) v)::text,
                        (SELECT choice FROM chat_votes WHERE poll_id=p.id AND user_id=?)
                        FROM chat_polls p WHERE conversation_id=? ORDER BY created_at DESC LIMIT 20""",user,chat){row->
                        buildJsonObject{
                            put("id",row.getString(1));put("question",row.getString(2))
                            put("choices",kotlinx.serialization.json.Json.parseToJsonElement(row.getString(3)))
                            put("votes",kotlinx.serialization.json.Json.parseToJsonElement(row.getString(4)?:"{}"))
                            put("mine",row.getString(5)?.toIntOrNull() ?: -1)
                        }
                    }
                }
                call.respond(buildJsonObject{put("items",JsonArray(items))})
            }
            post {
                val user=callerIdentity().userId
                val chat=call.parameters["id"]?.toUuidOrNull() ?: throw AppException.BadRequest("Чат")
                val body=call.receive<PollInput>()
                val choices=body.choices.map{it.trim()}
                if(body.question.isBlank() || body.question.length>200 || choices.size !in 2..10 ||
                    choices.any{it.isBlank() || it.length>80} || choices.distinct().size!=choices.size)
                    throw AppException.BadRequest("Введите вопрос и от 2 до 10 разных вариантов")
                val id=UUID.randomUUID()
                db.transaction{c->
                    access(c,chat,user,true)
                    c.update("INSERT INTO chat_polls(id,conversation_id,author,question,choices) VALUES(?,?,?,?,?::jsonb)",
                        id,chat,user,body.question.trim(),JsonArray(choices.map{JsonPrimitive(it)}).toString())
                }
                call.respond(buildJsonObject{put("id",id.toString())})
            }
            put("/{poll}") {
                val user=callerIdentity().userId
                val chat=call.parameters["id"]?.toUuidOrNull() ?: throw AppException.BadRequest("Чат")
                val poll=call.parameters["poll"]?.toUuidOrNull() ?: throw AppException.BadRequest("Опрос")
                val choice=call.receive<VoteInput>().choice
                db.transaction{c->
                    access(c,chat,user,true)
                    val count=c.queryOne("SELECT jsonb_array_length(choices) FROM chat_polls WHERE id=? AND conversation_id=?",poll,chat){it.getInt(1)}
                    if(count==null || choice !in 0 until count)throw AppException.BadRequest("Вариант недоступен")
                    c.update("""INSERT INTO chat_votes VALUES(?,?,?) ON CONFLICT(poll_id,user_id)
                        DO UPDATE SET choice=excluded.choice""",poll,user,choice)
                }
                call.respond(buildJsonObject{put("ok",true)})
            }
        }
    }
}

@Serializable private data class PollInput(val question:String,val choices:List<String>)
@Serializable private data class VoteInput(val choice:Int)
