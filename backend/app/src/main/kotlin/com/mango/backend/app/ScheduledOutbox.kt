package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import com.mango.backend.messaging.*
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.sql.Connection
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Serializable
private data class ScheduledInput(val due: Long, val message: SendMessageRequest)

private fun validDue(ms: Long): Instant {
    val now = Instant.now()
    val due = Instant.ofEpochMilli(ms)
    if (due <= now || due > now.plus(30, ChronoUnit.DAYS)) {
        throw AppException.BadRequest("Выберите время в пределах следующих 30 дней")
    }
    return due
}

private fun opId(id: String?): UUID = id?.toUuidOrNull()
    ?: throw AppException.BadRequest("Некорректный идентификатор")

private fun Connection.allowSchedule(owner: UUID, chat: UUID) {
    if (isBlocked(owner) || queryOne("SELECT 1 FROM users WHERE id=? AND deleted_at IS NULL",owner){true} != true)
        throw AppException.Forbidden()
    val repo = MessagingRepository()
    repo.membership(this, chat, owner) ?: throw AppException.Forbidden()
    repo.requireLegacyWritesAllowed(this, chat)
}

private fun Connection.validateMessage(owner: UUID, chat: UUID, m: SendMessageRequest) {
    val files = m.attachmentIds
    val valid = if (m.type == "TEXT") files.isEmpty() && !m.body.isNullOrBlank()
        else m.type in setOf("FILE","IMAGE","VIDEO","VOICE") && files.isNotEmpty()
    if (!valid || (m.body?.length ?: 0)>8192 || m.body?.contains('\u0000')==true ||
        files.size > 20 || files.distinct().size != files.size)
        throw AppException.BadRequest("Проверьте текст и вложения")
    m.replyToId?.let {
        if(queryOne("SELECT 1 FROM messages WHERE id=? AND conversation_id=? AND deleted_at IS NULL",it,chat){true}!=true)
            throw AppException.BadRequest("Сообщение недоступно")
    }
    val bytes = files.sumOf { file ->
        queryOne("""SELECT size_bytes FROM attachments WHERE id=? AND owner_id=? AND conversation_id=?
            AND scan_status='CLEAN' AND uploaded_at IS NOT NULL AND message_id IS NULL
            AND deleted_at IS NULL AND task_id IS NULL AND task_comment_id IS NULL""",file,owner,chat){it.getLong(1)}
            ?: throw AppException.BadRequest("Вложение недоступно")
    }
    if(bytes > 25L*1024*1024)throw AppException.BadRequest("Лимит вложений — 25 МБ")
}

internal fun Route.scheduleRoutes(db:Database) {
    authenticate(JWT_AUTH) {
        route("/v1/conversations/{id}/scheduled") {
            get {
                val owner=callerIdentity().userId
                val chat=opId(call.parameters["id"])
                val rows=db.readOnly { c ->
                    c.allowSchedule(owner,chat)
                    c.query("""SELECT operation_id,due_at,payload->>'body',state,payload->'attachmentIds'
                            FROM scheduled_outbox WHERE owner_id=? AND conversation_id=?
                            AND state IN ('pending','sending','failed') ORDER BY due_at""",owner,chat){r->
                        buildJsonObject {
                            put("id",r.getString(1));put("due",r.getTimestamp(2).time)
                            put("body",r.getString(3).orEmpty());put("state",r.getString(4))
                            put("files",r.getString(5)?.let{ApiJson.parseToJsonElement(it).jsonArray.size}?:0)
                        }
                    }
                }
                call.response.headers.append("Cache-Control","no-store")
                call.respond(buildJsonObject{put("items",JsonArray(rows));put("maxDays",30)})
            }
            post {
                val owner=callerIdentity().userId
                val chat=opId(call.parameters["id"])
                val input=call.receive<ScheduledInput>()
                val m=input.message
                val id=opId(m.clientMsgId)
                val due=validDue(input.due)
                val json=ApiJson.encodeToString(SendMessageRequest.serializer(),m)
                db.transaction {c->
                    c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE",owner){true}
                    c.allowSchedule(owner,chat)
                    val match=c.queryOne("""SELECT conversation_id=? AND payload=?::jsonb AND due_at=? AND state='pending'
                        FROM scheduled_outbox WHERE owner_id=? AND operation_id=?""",chat,json,due,owner,id){it.getBoolean(1)}
                    if(match==true)return@transaction
                    if(match!=null)throw AppException.Conflict("Запись уже изменилась. Откройте отложенные сообщения")
                    c.validateMessage(owner,chat,m)
                    if(c.queryOne("""SELECT count(*) FROM scheduled_outbox WHERE owner_id=?
                         AND state NOT IN ('sent','cancelled')""",owner){it.getInt(1)}!! >= 100)
                        throw AppException.BadRequest("Не больше 100 отложенных сообщений")
                    c.update("""INSERT INTO scheduled_outbox(owner_id,conversation_id,operation_id,due_at,payload)
                        VALUES(?,?,?,?,?::jsonb)""",owner,chat,id,due,json)
                }
                call.respond(buildJsonObject{put("id",id.toString());put("due",input.due)})
            }
            delete("/{op}") {
                val owner=callerIdentity().userId
                val chat=opId(call.parameters["id"])
                val id=opId(call.parameters["op"])
                val n=db.transaction {c->
                    c.update("""UPDATE scheduled_outbox SET state='cancelled',payload=NULL
                        WHERE owner_id=? AND conversation_id=? AND operation_id=? AND state IN ('pending','failed')""",
                        owner,chat,id)
                }
                if(n!=1)throw AppException.Conflict("Отправка уже началась или запись недоступна")
                call.respond(buildJsonObject{put("cancelled",true)})
            }
            put("/{op}") {
                val owner=callerIdentity().userId
                val chat=opId(call.parameters["id"])
                val id=opId(call.parameters["op"])
                val due=validDue(call.receive<JsonObject>()["due"]?.jsonPrimitive?.longOrNull ?: 0)
                val n=db.transaction {c->
                    c.allowSchedule(owner,chat)
                    c.update("""UPDATE scheduled_outbox SET due_at=?,retry_at=NULL
                        WHERE owner_id=? AND conversation_id=? AND operation_id=? AND state='pending'""",due,owner,chat,id)
                }
                if(n!=1)throw AppException.Conflict("Нельзя перенести эту отправку")
                call.respond(buildJsonObject{put("due",due.toEpochMilli())})
            }
        }
    }
}

private data class Pending(val owner:UUID,val chat:UUID,val id:UUID,val payload:String,val attempt:Int)

// A worker claims a job in a short transaction. Retrying after a crash uses the same
// clientMsgId and the normal message service, including membership, attachment and rate checks.
internal suspend fun deliverScheduled(db:Database, service:MessageService) {
    db.transaction{c->c.update("DELETE FROM scheduled_outbox WHERE created_at < now()-interval '37 days'")}
    repeat(12){
        val job=db.transaction { c ->
            c.queryOne("""WITH ready AS (
              SELECT owner_id,operation_id FROM scheduled_outbox
              WHERE state IN ('pending','sending') AND due_at<=now() AND (retry_at IS NULL OR retry_at<=now())
              ORDER BY due_at LIMIT 1 FOR UPDATE SKIP LOCKED)
              UPDATE scheduled_outbox o SET state='sending',attempts=o.attempts+1,retry_at=now()+interval '2 minutes'
              FROM ready r WHERE o.owner_id=r.owner_id AND o.operation_id=r.operation_id
              RETURNING o.owner_id,o.conversation_id,o.operation_id,o.payload,o.attempts"""){r->
                Pending(r.getObject(1,UUID::class.java),r.getObject(2,UUID::class.java),r.getObject(3,UUID::class.java),r.getString(4),r.getInt(5))
            }
        } ?: return
        val outcome=try{
            db.readOnly { c -> c.allowSchedule(job.owner,job.chat) }
            service.send(job.owner,job.chat,ApiJson.decodeFromString(SendMessageRequest.serializer(),job.payload))
            "sent"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            if(job.attempt>=8 || (e is AppException && e !is AppException.RateLimited)) "failed" else "pending"
        }
        db.transaction { c->
            c.update("""UPDATE scheduled_outbox SET state=?, payload=CASE WHEN ?='sent' THEN NULL ELSE payload END,
                 retry_at=now()+interval '60 seconds' WHERE owner_id=? AND operation_id=? AND attempts=? AND state='sending'""",
                 outcome,outcome,job.owner,job.id,job.attempt)
        }
    }
}
