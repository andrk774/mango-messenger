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
import java.sql.ResultSet

/** Same permissions as the individual admin screens. No call-gateway request on the home screen. */
internal fun Route.adminDeskRoutes(db: Database, admin: AdminService) {
    for ((name, type) in listOf("desk.js" to "application/javascript", "desk.css" to "text/css")) {
        get("/admin/$name") {
            call.response.headers.append("Cache-Control", "no-store")
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            val resource = checkNotNull(AdminService::class.java.classLoader.getResource("admin/$name"))
            call.respondText(resource.readText(), ContentType.parse(type))
        }
    }
    authenticate(JWT_AUTH) {
        route("/v1/admin/desk") {
            get {
                val actor = callerIdentity().userId
                call.response.headers.append("Cache-Control", "private, no-store")
                call.respond(db.readOnly { c ->
                    val role = admin.requireAdmin(c, actor, "overview")
                    buildJsonObject {
                        put("role", role)
                        put("community", c.communityStats())
                        if (ServiceRoles.allows(role, "analytics")) put("daily", c.dailyActivity())
                        if (ServiceRoles.allows(role, "moderate")) {
                            put("reports", c.queueCounts(true))
                            put("support", c.queueCounts(false))
                        }
                    }
                })
            }
            // Keep user search terms out of URLs, server access logs and native-bridge path checks.
            for (section in listOf("users", "reports", "support")) post("/$section") {
                val actor = callerIdentity().userId
                val body = call.receive<JsonObject>()
                call.response.headers.append("Cache-Control", "private, no-store")
                call.respond(db.readOnly { c ->
                    admin.requireAdmin(c, actor, "moderate")
                    val search = DeskSearch(body)
                    val rows = when (section) {
                        "users" -> c.findUsers(search)
                        else -> c.findCases(search, section == "reports")
                    }
                    buildJsonObject {
                        put("items", JsonArray(rows.take(PAGE_SIZE)))
                        put("hasMore", rows.size > PAGE_SIZE)
                        if (section != "users") put("counts", c.queueCounts(section == "reports"))
                    }
                })
            }
        }
    }
}

private const val PAGE_SIZE = 50

private class DeskSearch(body: JsonObject) {
    val offset = body.number("offset", 1_000_000).toInt().also {
        if (it < 0 || it % PAGE_SIZE != 0) invalid("Неверная страница")
    }
    val filter = body.text("filter", 24)
    val term = (body["q"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        ?.takeIf { it.length <= 120 && '\u0000' !in it } ?: invalid("Некорректная строка поиска")
    val direction = when (body.text("order", 10)) {
        "new" -> "DESC"
        "old" -> "ASC"
        else -> invalid("Неверный порядок сортировки")
    }
}

// Only constants enter the SQL. The search term is a literal substring, including %, _ and quotes.
private fun Connection.findUsers(search: DeskSearch): List<JsonObject> {
    val condition = when (search.filter) {
        "ALL" -> "TRUE"
        "ACTIVE" -> "b.user_id IS NULL AND u.email_verified"
        "BLOCKED" -> "b.user_id IS NOT NULL"
        "UNVERIFIED" -> "NOT u.email_verified"
        "STAFF" -> "r.service_role <> 'USER'"
        "PREMIUM" -> "a.subscription_until > now()"
        else -> invalid("Неизвестный фильтр пользователей")
    }
    return query(
        """SELECT u.id, u.username, u.display_name, u.email, u.email_verified, u.created_at,
                  b.user_id IS NOT NULL blocked, COALESCE(a.points, 0) points,
                  a.subscription_until, r.service_role
             FROM users u
             LEFT JOIN user_blocks b ON b.user_id=u.id
             LEFT JOIN account_balances a ON a.user_id=u.id
             LEFT JOIN service_admins s ON s.user_id=u.id
             CROSS JOIN LATERAL (SELECT mango_effective_role(u.id::text,
                 COALESCE(s.role,'USER'),'OWNER','USER') AS service_role) r
             CROSS JOIN (SELECT lower(?::text) AS term) q
            WHERE u.deleted_at IS NULL AND NOT EXISTS(SELECT FROM notice_sender ns WHERE ns.uid=u.id) AND $condition
              AND (q.term='' OR strpos(lower(u.email::text),q.term)>0
                   OR strpos(lower(u.username::text),q.term)>0 OR strpos(lower(u.display_name),q.term)>0
                   OR u.id::text=q.term)
            ORDER BY u.created_at ${search.direction}, u.id LIMIT ? OFFSET ?""",
        search.term, PAGE_SIZE + 1, search.offset
    ) { r ->
        buildJsonObject {
            put("id", r.getString("id"))
            put("name", r.getString("display_name"))
            put("email", r.getString("email"))
            put("username", r.getString("username"))
            put("role", r.getString("service_role"))
            put("verified", r.getBoolean("email_verified"))
            put("blocked", r.getBoolean("blocked"))
            put("points", r.getLong("points"))
            put("subscriptionUntil", r.stringOrNull("subscription_until"))
            put("createdAt", r.instantText("created_at"))
        }
    }
}

private fun ResultSet.instantText(column: String) = getTimestamp(column).toInstant().toString()

private fun Connection.queueCounts(reports: Boolean): JsonObject {
    val source = if (reports) "user_reports" else "support_tickets"
    return buildJsonObject {
        query("SELECT status, count(*) FROM $source GROUP BY status") {
            it.getString(1) to it.getLong(2)
        }.forEach { (status, count) -> put(status, count) }
    }
}

private fun Connection.findCases(search: DeskSearch, reports: Boolean): List<JsonObject> {
    val states = if (reports) listOf("OPEN", "REVIEWING", "RESOLVED", "REJECTED")
                 else listOf("OPEN", "IN_PROGRESS", "WAITING_USER", "CLOSED")
    val status = when (search.filter) {
        "ALL" -> "TRUE"
        "PENDING" -> if (reports) "t.status IN ('OPEN','REVIEWING')" else "t.status IN ('OPEN','IN_PROGRESS')"
        in states -> "t.status = q.wanted"
        else -> invalid("Неизвестный статус")
    }
    val fields = if (reports) "t.reporter_id, t.target_id, t.reason, t.resolution, b.username AS target"
                 else "t.subject, t.user_id, t.updated_at"
    val source = if (reports) """user_reports t LEFT JOIN users a ON a.id=t.reporter_id
                              LEFT JOIN users b ON b.id=t.target_id"""
                 else "support_tickets t LEFT JOIN users a ON a.id=t.user_id"
    val match = if (reports) """strpos(lower(t.reason), q.term)>0 OR strpos(lower(b.username::text),q.term)>0
                               OR t.reporter_id::text=q.term OR t.target_id::text=q.term"""
                else "strpos(lower(t.subject),q.term)>0 OR t.user_id::text=q.term"
    val sort = if (reports) "t.created_at" else "t.updated_at"
    return query(
        """SELECT t.id, t.created_at, t.status, a.username AS author, $fields FROM $source
             CROSS JOIN (SELECT lower(?::text) AS term, ?::text AS wanted) q
            WHERE $status AND (q.term='' OR strpos(lower(a.username::text),q.term)>0 OR t.id::text=q.term OR $match)
            ORDER BY $sort ${search.direction}, t.id LIMIT ? OFFSET ?""",
        search.term, search.filter, PAGE_SIZE + 1, search.offset
    ) { r ->
        buildJsonObject {
            put("id", r.getString("id"))
            put("status", r.getString("status"))
            put("author", r.stringOrNull("author"))
            put("createdAt", r.instantText("created_at"))
            if (reports) {
                for (field in listOf("reporter_id", "target_id", "reason", "resolution", "target"))
                    put(field, r.stringOrNull(field))
            } else {
                put("userId", r.getString("user_id"))
                put("subject", r.getString("subject"))
                put("updatedAt", r.instantText("updated_at"))
            }
        }
    }
}

private fun Connection.communityStats() = queryOne(
    """SELECT (SELECT count(*) FROM hub_spaces) spaces,
              (SELECT count(*) FROM hub_channels WHERE NOT archived) channels,
              (SELECT count(*) FROM hub_channels WHERE NOT archived AND kind='forum') forums,
              (SELECT count(DISTINCT uid) FROM hub_voice WHERE seen>now()-interval '18 seconds') voice"""
) { r -> buildJsonObject {
    for (key in listOf("spaces", "channels", "forums", "voice")) put(key, r.getLong(key))
} }!!
