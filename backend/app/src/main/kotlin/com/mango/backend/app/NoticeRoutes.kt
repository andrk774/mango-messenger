package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import io.ktor.http.ContentType
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import java.sql.Connection
import java.time.Duration
import java.time.ZoneId
import java.util.UUID

private fun RoutingContext.privateNotice() {
    call.response.headers.append("Cache-Control","private, no-store")
}

internal fun Route.noticeRoutes(db: Database, batches: NoticeBatches, web: NoticeWebPush, limiter: RateLimiter) {
    for (path in listOf("web/notices.js","web/notices.css","web/notice-worker.js","admin/notices.js","admin/notices.css")) {
        get("/$path") {
            call.response.headers.append("Cache-Control","no-store")
            call.response.headers.append("X-Content-Type-Options","nosniff")
            val file = checkNotNull(AdminService::class.java.classLoader.getResource(path))
            call.respondText(file.readText(),ContentType.parse(if (path.endsWith(".css")) "text/css" else "application/javascript"))
        }
    }
    authenticate(JWT_AUTH) {
        route("/v1/admin/notifications") {
            post("/preview") {
                privateNotice()
                call.respond(batches.preview(callerIdentity().userId,call.receive()))
            }
            post {
                privateNotice()
                val actor = callerIdentity().userId
                val allowance = limiter.acquire("notice:$actor",20,Duration.ofMinutes(1))
                if (!allowance.allowed) throw AppException.RateLimited(allowance.retryAfterSeconds)
                call.respond(batches.create(actor,call.receive()))
            }
            get {
                privateNotice()
                call.respond(batches.history(callerIdentity().userId))
            }
        }

        route("/v1/notifications") {
            get {
                privateNotice()
                val actor = callerIdentity().userId
                val params = call.request.queryParameters
                val before = params["before"]?.let {
                    runCatching { UUID.fromString(it) }.getOrNull() ?: invalid("Неверный курсор")
                }
                if (params["countOnly"] == "true") {
                    val count = db.readOnly { it.unreadNotices(actor) }
                    call.respond(buildJsonObject { put("unread",count) })
                } else {
                    call.respond(db.readOnly { it.inbox(actor,before,params["unread"]=="true") })
                }
            }
            post("/actions") {
                privateNotice()
                val actor = callerIdentity().userId
                val body = call.receive<JsonObject>()
                val action = body.text("action",20)
                call.respond(db.transaction { c ->
                    val n = when (action) {
                        "read" -> c.update("UPDATE notifications SET read_at=now() WHERE user_id=? AND id=? AND read_at IS NULL",actor,body.id("id"))
                        "readAll" -> c.update("UPDATE notifications SET read_at=now() WHERE user_id=? AND read_at IS NULL",actor)
                        "remove" -> c.update("DELETE FROM notifications WHERE user_id=? AND id=?",actor,body.id("id"))
                        "clearRead" -> c.update("DELETE FROM notifications WHERE user_id=? AND read_at IS NOT NULL",actor)
                        else -> invalid("Неизвестное действие")
                    }
                    buildJsonObject { put("changed",n) }
                })
            }
            get("/settings") {
                privateNotice()
                val actor = callerIdentity().userId
                call.respond(db.readOnly { it.noticeSettings(actor) })
            }
            post("/settings") {
                privateNotice()
                val actor = callerIdentity().userId
                val p = call.receive<JsonObject>()
                val zone = p.text("zone",80)
                val start = p.number("from",1439).toInt()
                val end = p.number("to",1439).toInt()
                if (start<0 || end<0 || start==end) invalid("Укажите разные часы начала и окончания")
                if (zone !in ZoneId.getAvailableZoneIds()) invalid("Неизвестный часовой пояс")
                call.respond(db.transaction { c ->
                    if(c.queryOne("SELECT 1 FROM pg_timezone_names WHERE name=?",zone){true}!=true)
                        invalid("Часовой пояс недоступен")
                    c.update("""INSERT INTO notice_preference(uid,chats,tasks,service,team,quiet,from_minute,to_minute,zone)
                        VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(uid) DO UPDATE SET chats=EXCLUDED.chats,tasks=EXCLUDED.tasks,
                        service=EXCLUDED.service,team=EXCLUDED.team,quiet=EXCLUDED.quiet,
                        from_minute=EXCLUDED.from_minute,to_minute=EXCLUDED.to_minute,zone=EXCLUDED.zone""",
                        actor,p.flag("chats"),p.flag("tasks"),p.flag("service"),p.flag("team"),p.flag("quiet"),start,end,zone)
                    c.noticeSettings(actor)
                })
            }
            get("/web-push") {
                privateNotice()
                val session = callerIdentity().sessionId
                val bound = db.readOnly { c ->
                    c.queryOne("SELECT 1 FROM notice_subscription WHERE session_id=?",session) { true }==true
                }
                val publicKey = web.publicKey()
                call.respond(buildJsonObject { put("enabled",bound);put("key",publicKey) })
            }
            post("/web-push") {
                privateNotice()
                val request = call.receive<JsonObject>()
                val enabled = request.flag("enabled")
                web.subscribe(callerIdentity().sessionId,if(enabled) request.text("endpoint",2048) else null)
                call.respond(buildJsonObject { put("enabled",enabled) })
            }
        }
    }
}

private fun Connection.noticeSettings(uid: UUID): JsonObject =
    queryOne("""SELECT chats,tasks,service,team,quiet,from_minute,to_minute,zone FROM notice_preference
        WHERE uid=?""",uid) { r -> buildJsonObject {
        for(key in listOf("chats","tasks","service","team","quiet")) put(key,r.getBoolean(key))
        put("from",r.getInt("from_minute"))
        put("to",r.getInt("to_minute"))
        put("zone",r.getString("zone"))
    } } ?: buildJsonObject {
        for(key in listOf("chats","tasks","service","team")) put(key,true)
        put("quiet",false)
        put("from",1320)
        put("to",480)
        put("zone","UTC")
    }

internal const val VISIBLE_NOTICE = """
    (n.conversation_id IS NULL OR EXISTS (SELECT FROM conversation_members m
        WHERE m.conversation_id=n.conversation_id AND m.user_id=n.user_id AND m.left_at IS NULL))
    AND (n.message_id IS NULL OR EXISTS (SELECT FROM messages msg
        WHERE msg.id=n.message_id AND msg.deleted_at IS NULL))
    AND (n.task_id IS NULL OR notice_task_visible(n.user_id,n.task_id))"""

private fun Connection.unreadNotices(uid: UUID): Int =
    queryOne("SELECT count(*) FROM notifications n WHERE n.user_id=? AND n.read_at IS NULL AND $VISIBLE_NOTICE",uid) {
        it.getInt(1)
    }!!

private fun Connection.inbox(uid: UUID, before: UUID?, unreadOnly: Boolean): JsonObject {
    val count = unreadNotices(uid)
    // A cursor can disappear when the inbox is cleared on another device.
    val anchor = before?.let { id ->
        queryOne("SELECT created_at FROM notifications WHERE user_id=? AND id=?",uid,id) {
            it.getTimestamp(1).toInstant()
        } ?: throw AppException.Conflict("Лента изменилась. Обновите список уведомлений.")
    }
    val cursor = if (anchor == null) "" else "AND (n.created_at,n.id)<(?,?)"
    val params = if (anchor == null) arrayOf<Any?>(uid) else arrayOf<Any?>(uid,anchor,before)
    val filter = if(unreadOnly) "AND n.read_at IS NULL" else ""
    val rows = query("""SELECT n.id,n.created_at,n.read_at,n.type,n.conversation_id,n.task_id,n.message_id,
        COALESCE(n.payload->>'kind','other') category, n.payload->>'title' headline, n.payload->>'body' detail,
        u.display_name, t.title task_title, s.kind official, CASE WHEN s.uid IS NOT NULL THEN msg.body END content
        FROM notifications n LEFT JOIN messages msg ON msg.id=n.message_id
        LEFT JOIN users u ON u.id=msg.sender_id LEFT JOIN notice_sender s ON s.uid=u.id
        LEFT JOIN tasks t ON t.id=n.task_id WHERE n.user_id=? AND $VISIBLE_NOTICE $filter $cursor
        ORDER BY n.created_at DESC,n.id DESC LIMIT 31""",*params) { r ->
        val kind = r.getString("category")
        val caption = when (r.getString("type")) {
            "TASK_ASSIGNED" -> "Новая задача"
            "TASK_UPDATED" -> "Задача обновлена"
            "TASK_COMMENT" -> "Комментарий к задаче"
            "TASK_REMINDER" -> "Напоминание о задаче"
            else -> "Mango Messenger"
        }
        buildJsonObject {
            put("id",r.getString("id"))
            put("read",r.getTimestamp("read_at")!=null)
            put("createdAt",r.getTimestamp("created_at").toInstant().toString())
            put("kind",kind)
            put("official",r.getString("official")!=null)
            put("title",r.getString("display_name") ?: r.getString("headline") ?: caption)
            put("body",r.getString("content") ?: r.getString("task_title") ?: r.getString("detail") ?: "Новое сообщение")
            put("conversationId",r.stringOrNull("conversation_id"))
            put("messageId",r.stringOrNull("message_id"))
            put("taskId",r.stringOrNull("task_id"))
        }
    }
    return buildJsonObject {
        put("items",JsonArray(rows.take(30)))
        put("unread",count)
        put("hasMore",rows.size>30)
    }
}
