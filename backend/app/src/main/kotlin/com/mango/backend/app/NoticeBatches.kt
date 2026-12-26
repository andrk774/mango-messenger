package com.mango.backend.app

import com.mango.backend.auth.LoggingMailSender
import com.mango.backend.auth.MailSender
import com.mango.backend.common.*
import com.mango.backend.messaging.*
import com.mango.backend.sync.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.time.Instant
import java.util.UUID

internal const val NOTICE_AUDIENCE = """u.deleted_at IS NULL
    AND NOT EXISTS(SELECT FROM user_blocks b WHERE b.user_id=u.id)
    AND NOT EXISTS(SELECT FROM notice_sender n WHERE n.uid=u.id)"""

internal class NoticeBatches(
    private val db: Database,
    private val admin: AdminService,
    private val events: EventLog,
    private val bus: EventBus,
    private val fallback: MailSender,
    private val time: TimeSource,
) {
    private val repo = MessagingRepository()
    private val log = LoggerFactory.getLogger(NoticeBatches::class.java)
    private val mail = admin.mailSender(if (fallback is LoggingMailSender) object : MailSender {
        override suspend fun send(to: String, subject: String, body: String) = error("SMTP unavailable")
    } else fallback)

    private fun selection(body: JsonObject): String {
        val everyone = body.flag("everyone")
        val ids = body["ids"] as? JsonArray ?: invalid("Выберите получателей")
        if (everyone && ids.isNotEmpty() || !everyone && ids.size !in 1..1000)
            invalid("Выберите от 1 до 1000 пользователей или всю аудиторию")
        return ids.map { entry ->
            val key = (entry as? JsonPrimitive)?.contentOrNull
            runCatching { UUID.fromString(key) }.getOrNull()?.toString() ?: invalid("Неверный получатель")
        }.distinct().sorted().joinToString(",")
    }

    private val audience = """FROM users u WHERE $NOTICE_AUDIENCE
        AND (? OR u.id=ANY(string_to_array(?,',')::uuid[]))"""

    // Bind the preview to the ordered, eligible audience. A simple count cannot
    // distinguish a replacement recipient or a change in verified mail coverage.
    private val fingerprint =
        "encode(sha256(convert_to(COALESCE(string_agg(u.id::text || ':' || u.email_verified::text, ',' ORDER BY u.id),''),'UTF8')),'hex')"

    suspend fun preview(actor: UUID, body: JsonObject): JsonObject {
        val ids = selection(body)
        val result = db.readOnly { c ->
            admin.requireAdmin(c, actor)
            c.queryOne("SELECT count(*),count(*) FILTER(WHERE u.email_verified),$fingerprint $audience",
                ids.isEmpty(), ids) { Triple(it.getInt(1),it.getInt(2),it.getString(3)) }!!
        }
        val mailReady = fallback !is LoggingMailSender || admin.selectedMailConfig() != null
        return buildJsonObject {
            put("total", result.first)
            put("verified", result.second)
            put("audienceKey",result.third)
            put("mailReady", mailReady)
        }
    }

    suspend fun create(actor: UUID, body: JsonObject): JsonObject {
        val ids = selection(body)
        val requestId = body.id("requestId")
        val kind = body.text("kind", 12)
        if (kind !in setOf("service", "team")) invalid("Неизвестный отправитель")
        val content = body.text("body", 4000)
        if ('\u0000' in content) invalid("Недопустимый символ в тексте")
        val email = body.flag("email")
        val audienceKey = if ("audienceKey" in body) body.text("audienceKey",64) else null
        val expected = body.number("expected", Int.MAX_VALUE.toLong()).toInt()
        if (ids.isEmpty() && !body.flag("confirmAll")) invalid("Подтвердите отправку всей аудитории")
        val configured = !email || fallback !is LoggingMailSender || admin.selectedMailConfig() != null
        return db.transaction { c ->
            admin.requireAdmin(c, actor)
            val inserted = c.update("""INSERT INTO notice_batch(id,actor,kind,content,everyone,email_copy,selection)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(id) DO NOTHING""", requestId, actor, kind, content, ids.isEmpty(), email, ids)
            if (inserted == 0) {
                if (c.queryOne("""SELECT 1 FROM notice_batch WHERE id=? AND actor=? AND kind=?
                       AND content=? AND email_copy=? AND selection=?""",
                        requestId, actor, kind, content, email, ids) { true } != true)
                    throw AppException.Conflict("Этот идентификатор уже использован")
            } else {
                if (!configured) invalid("Сначала настройте SMTP")
                val count = c.update("""INSERT INTO notice_delivery(batch,uid,mail_to,mail_state)
                    SELECT ?,u.id,CASE WHEN ? AND u.email_verified THEN u.email::text END,
                    CASE WHEN NOT ? THEN 'none' WHEN u.email_verified THEN 'waiting' ELSE 'skipped' END
                    $audience""", requestId, email, email, ids.isEmpty(), ids)
                if (count < 1) invalid("Нет доступных получателей")
                val changed = audienceKey != null && c.queryOne(
                    "SELECT $fingerprint FROM notice_delivery d JOIN users u ON d.uid=u.id WHERE d.batch=?",
                    requestId
                ) { it.getString(1) } != audienceKey
                if (count != expected || changed)
                    throw AppException.Conflict("Состав получателей изменился. Проверьте предпросмотр.")
                c.update("UPDATE notice_batch SET total=? WHERE id=?", count, requestId)
                c.update("""INSERT INTO admin_audit(actor_id,action,target,detail)
                    VALUES (?,'NOTICE_SEND',?,?)""",actor,requestId.toString(),"$kind · $count · email=$email")
            }
            summary(c, actor, requestId)
        }
    }

    suspend fun history(actor: UUID) = db.readOnly { c ->
        admin.requireAdmin(c, actor)
        JsonArray(summaries(c, actor))
    }

    private fun summary(c: Connection, actor: UUID, id: UUID): JsonObject =
        summaries(c, actor, id).singleOrNull() ?: throw AppException.NotFound("Рассылка")

    // The dashboard polls this endpoint. Aggregate only the batches it can show,
    // using one snapshot rather than a separate round trip per row.
    private fun summaries(c: Connection, actor: UUID, id: UUID? = null): List<JsonObject> = c.query(
        """SELECT b.id,b.kind,b.total,b.email_copy,b.stopped,b.created_at,
            count(*) FILTER(WHERE d.state='saved') saved, count(*) FILTER(WHERE d.state='skipped') skipped,
            count(*) FILTER(WHERE d.mail_state='sent') mailed,
            count(*) FILTER(WHERE d.mail_state='failed') failed,
            count(*) FILTER(WHERE d.mail_state='skipped') omitted,
            count(*) FILTER(WHERE d.mail_state IN ('waiting','sending')) awaiting
            FROM notice_batch b JOIN notice_delivery d ON b.id=d.batch
            WHERE b.id IN (
                SELECT id FROM notice_batch WHERE actor=? AND (?::uuid IS NULL OR id=?)
                ORDER BY created_at DESC,id LIMIT 15
            )
            GROUP BY b.id ORDER BY b.created_at DESC,b.id""", actor, id, id
    ) { r -> buildJsonObject {
        put("id", r.getString("id"))
        put("kind", r.getString("kind"))
        put("email", r.getBoolean("email_copy"))
        put("stopped", r.getBoolean("stopped"))
        put("createdAt", r.getTimestamp("created_at").toInstant().toString())
        for (key in listOf("total","saved","skipped","mailed","failed","omitted","awaiting")) put(key, r.getInt(key))
    } }

    private fun authorized(c: Connection, actor: UUID): Boolean = try {
        admin.requireAdmin(c, actor)
        c.queryOne("SELECT 1 FROM users WHERE id=? AND deleted_at IS NULL",actor) { true } == true
    } catch (_: AppException.Forbidden) { false }

    private fun sender(c: Connection, kind: String): UUID {
        c.queryOne("SELECT uid FROM notice_sender WHERE kind=?",kind) { it.uuid("uid") }?.let { return it }
        c.queryOne("SELECT pg_advisory_xact_lock(9281440)") { true }
        c.queryOne("SELECT uid FROM notice_sender WHERE kind=?",kind) { it.uuid("uid") }?.let { return it }
        val uid = UUID.randomUUID()
        val name = if (kind == "team") "Команда Mango" else "Сервис Mango"
        c.update("""INSERT INTO users(id,email,username,display_name,email_verified,password_hash)
            VALUES(?,?,?,?,false,'!')""", uid, "$uid@notifications.invalid",
            "mango_"+kind+"_"+uid.toString().take(8),name)
        c.update("INSERT INTO notice_sender(kind,uid) VALUES(?,?)",kind,uid)
        return uid
    }

    private fun deliver(c: Connection, uid: UUID, from: UUID, id: UUID, content: String): List<StoredEvent> {
        val now = time.now()
        val direct = listOf(uid.toString(),from.toString()).sorted().joinToString(":")
        val created = repo.insertConversation(c,UUID.randomUUID(),"DIRECT",null,from,direct,now)
        val chat = created ?: checkNotNull(repo.findByDirectKey(c,direct))
        if (created != null) {
            repo.insertMember(c,chat,uid,"MEMBER",now)
            repo.insertMember(c,chat,from,"MEMBER",now)
        } else if (repo.membership(c,chat,uid) == null || repo.membership(c,chat,from) == null) {
            // Never reopen a departed chat. Its missing event would otherwise roll
            // back every other delivery in the same worker transaction.
            skip(c,id,uid)
            return emptyList()
        }
        val mid = UUID.randomUUID()
        repo.insertMessage(c,mid,chat,from,"notice-$id",repo.nextSeq(c,chat),"TEXT",content,null,now)
        repo.touchConversation(c,chat,mid,now)
        val message = checkNotNull(repo.messageById(c,mid))
        val changes = mutableListOf<OutgoingEvent>()
        if (created != null) {
            val view = checkNotNull(repo.conversationFor(c,uid,chat))
            changes.add(OutgoingEvent(EventScope.CONVERSATION,chat,EventTypes.CONVERSATION_CREATED,
                ApiJson.encodeToString(ConversationCreatedPayload(view)),listOf(uid)))
        }
        changes.add(OutgoingEvent(EventScope.CONVERSATION,chat,EventTypes.MESSAGE_CREATED,
            ApiJson.encodeToString(MessageCreatedPayload(message)),listOf(uid)))
        val stored = events.append(c,changes)
        // A muted service chat retains its inbox entry. Mute is applied separately to both push transports.
        val notification = checkNotNull(c.queryOne(
            "SELECT id FROM notifications WHERE message_id=? AND user_id=?",mid,uid) { it.uuid("id") })
        c.update("UPDATE notice_delivery SET state='saved',notification_id=? WHERE batch=? AND uid=?",notification,id,uid)
        return stored
    }

    private data class Job(val id: UUID, val actor: UUID, val kind: String, val text: String)

    private fun skip(c: Connection, batch: UUID, uid: UUID) {
        c.update("""UPDATE notice_delivery SET state='skipped',mail_to=NULL,
            mail_state=CASE WHEN mail_state='waiting' THEN 'skipped' ELSE mail_state END
            WHERE batch=? AND uid=?""",batch,uid)
    }

    internal suspend fun step(): Int {
        val changes = db.transaction { c ->
            val job = c.queryOne("""SELECT id,actor,kind,content FROM notice_batch WHERE finished_at IS NULL
                ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED""") {
                Job(it.uuid("id"),it.uuid("actor"),it.getString("kind"),it.getString("content"))
            } ?: return@transaction emptyList<StoredEvent>()
            if (!authorized(c,job.actor)) {
                c.update("""UPDATE notice_delivery SET state=CASE WHEN state='pending' THEN 'skipped' ELSE state END,
                    mail_state=CASE WHEN mail_state='waiting' THEN 'skipped' ELSE mail_state END, mail_to=NULL
                    WHERE batch=? AND (state='pending' OR mail_state='waiting')""",job.id)
                c.update("UPDATE notice_batch SET stopped=true,finished_at=now() WHERE id=?",job.id)
                return@transaction emptyList()
            }
            val from = sender(c,job.kind)
            val recipients = c.query("""SELECT uid FROM notice_delivery WHERE batch=? AND state='pending'
                ORDER BY uid LIMIT 25 FOR UPDATE""",job.id) { it.uuid("uid") }
            val stored = recipients.flatMap { uid ->
                if (c.queryOne("SELECT 1 FROM users u WHERE u.id=? AND $NOTICE_AUDIENCE FOR SHARE",uid){ true } == true)
                    deliver(c,uid,from,job.id,job.text)
                else {
                    skip(c,job.id,uid)
                    emptyList()
                }
            }
            c.update("""UPDATE notice_batch SET finished_at=now() WHERE id=? AND
                NOT EXISTS(SELECT FROM notice_delivery WHERE batch=? AND state='pending')""",job.id,job.id)
            stored
        }
        if (changes.isNotEmpty()) bus.publish(changes)
        return changes.count { it.type==EventTypes.MESSAGE_CREATED }
    }

    private data class Letter(val batch: UUID,val uid: UUID,val address: String,val text: String,val attempt: Int)

    internal suspend fun sendMail(): Boolean {
        val item = db.transaction { c ->
            val candidate = c.queryOne("""SELECT b.id,b.content,d.uid,b.actor,d.attempts,d.mail_to,
                EXISTS(SELECT FROM users u WHERE u.id=d.uid AND u.email_verified AND u.email::text=d.mail_to
                    AND $NOTICE_AUDIENCE) eligible
                FROM notice_delivery d JOIN notice_batch b ON b.id=d.batch
                WHERE d.state='saved' AND d.mail_state IN ('waiting','sending') AND retry_at<=now()
                ORDER BY retry_at LIMIT 1 FOR UPDATE OF d SKIP LOCKED""") {
                Triple(Letter(it.uuid("id"),it.uuid("uid"),it.getString("mail_to"),it.getString("content"),
                    it.getInt("attempts")+1),it.uuid("actor"),it.getBoolean("eligible"))
            } ?: return@transaction null
            val letter = candidate.first
            if (!candidate.third || !authorized(c,candidate.second) || letter.attempt>5) {
                c.update("UPDATE notice_delivery SET mail_state=?,mail_to=NULL WHERE batch=? AND uid=?",
                    if(letter.attempt>5) "failed" else "skipped",letter.batch,letter.uid)
                return@transaction null
            }
            c.update("""UPDATE notice_delivery SET mail_state='sending',attempts=attempts+1,
                retry_at=now()+interval '5 minutes' WHERE batch=? AND uid=?""",letter.batch,letter.uid)
            letter
        } ?: return false
        val state = try {
            mail.send(item.address,"Уведомление Mango Messenger",item.text)
            "sent"
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { if(item.attempt>=5) "failed" else "waiting" }
        db.transaction { c ->
            c.update("""UPDATE notice_delivery SET mail_state=?,retry_at=now()+interval '1 minute'*attempts,
                mail_to=CASE WHEN ?='waiting' THEN mail_to END WHERE batch=? AND uid=? AND attempts=?""",
                state,state,item.batch,item.uid,item.attempt)
        }
        return true
    }

    fun start(scope: CoroutineScope, web: NoticeWebPush) {
        fun run(name: String, wait: Long, work: suspend () -> Unit) = scope.launch {
            while (isActive) {
                try { work() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { log.warn("Не удалось обработать очередь Mango ({})",name) }
                delay(wait)
            }
        }
        run("inbox",1000) { step() }
        run("smtp",1200) { repeat(5) { if (!sendMail()) return@run } }
        run("webpush",1000) { repeat(10) { if (!web.sendOne()) return@run } }
    }
}
