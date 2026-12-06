package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import com.mango.backend.messaging.*
import com.mango.backend.realtime.ClientSession
import com.mango.backend.realtime.WebSocketHub
import io.ktor.http.*
import io.ktor.server.auth.authenticate
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal fun cloudboxHash(value: String): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
private fun cloudboxRandom() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
internal fun cloudboxRedirect(value: String?): String? = value?.takeIf {
    runCatching { val u = URI(it); u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null && u.query == null && u.fragment == null && u.path == "/api/connections/messenger/callback" }.getOrDefault(false)
}
private val pkceValue = Regex("[A-Za-z0-9_-]{43}")
private data class CloudboxGrant(val user: UUID, val session: UUID, val scope: Set<String>)

/** Optional dedicated OAuth client; no administrative or ordinary JWT access is delegated. */
fun Route.cloudboxRoutes(db: Database, conversations: ConversationService, messages: MessageService, hub: WebSocketHub,
    callback: String? = cloudboxRedirect(System.getenv("CLOUDBOX_REDIRECT_URI"))) {
    suspend fun grant(token: String, scope: String): CloudboxGrant {
        if (!token.startsWith("mcb_") || token.length != 47) throw AppException.Unauthorized()
        return db.readOnly { c ->
            val g = c.queryOne("SELECT user_id,session_id,scope FROM cloudbox_grants WHERE hash=? AND expires_at>now()", cloudboxHash(token)) {
                CloudboxGrant(it.getObject(1,UUID::class.java), it.getObject(2,UUID::class.java), it.getString(3).split(" ").toSet())
            } ?: throw AppException.Unauthorized()
            if (!c.accountSessionAllowed(g.user,g.session)) throw AppException.Unauthorized()
            // Follow refresh rotation: logging out the live successor must also
            // stop a grant created by an earlier access token in that chain.
            val live=c.queryOne("""WITH RECURSIVE chain AS (
                SELECT id,expires_at,revoked_at FROM sessions WHERE id=? AND user_id=?
                UNION ALL SELECT s.id,s.expires_at,s.revoked_at FROM sessions s JOIN chain p ON s.previous_session_id=p.id WHERE s.user_id=?
              ) SELECT 1 FROM chain WHERE revoked_at IS NULL AND expires_at>now() LIMIT 1""",g.session,g.user,g.user){true}==true
            if(!live)throw AppException.Unauthorized()
            if (scope !in g.scope) throw AppException.Forbidden("Доступ не предоставлен")
            g
        }
    }
    fun RoutingContext.bearer() = call.request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ").orEmpty()
    get("/cloudbox-connect") {
        if (callback == null) throw AppException.NotFound("Интеграция CloudBox не настроена")
        call.response.headers.append("Cache-Control","no-store")
        call.response.headers.append("Referrer-Policy","no-referrer")
        call.response.headers.append("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'")
        call.respondText(checkNotNull(javaClass.classLoader.getResource("web/cloudbox-connect.html")).readText(),ContentType.Text.Html)
    }
    get("/cloudbox-connect.js") {
        call.respondText(checkNotNull(javaClass.classLoader.getResource("web/cloudbox-connect.js")).readText(),ContentType.Application.JavaScript)
    }
    get("/cloudbox-connect.css") {
        call.respondText(checkNotNull(javaClass.classLoader.getResource("web/cloudbox-connect.css")).readText(),ContentType.Text.CSS)
    }
    authenticate(JWT_AUTH) {
        post("/v1/cloudbox/authorize") {
            if (callback == null) throw AppException.NotFound("Интеграция не настроена")
            val p=call.receive<JsonObject>(); fun v(k:String)=p[k]?.jsonPrimitive?.content.orEmpty()
            val scope=v("scope").split(" ").filter(String::isNotBlank).toSet()
            if(v("client_id")!="cloudbox" || v("redirect_uri")!=callback || v("response_type")!="code" ||
                v("code_challenge_method")!="S256" || !pkceValue.matches(v("code_challenge")) ||
                !pkceValue.matches(v("state")) || "contacts" !in scope || !setOf("contacts","messages").containsAll(scope))
                throw AppException.BadRequest("Неверный запрос подключения")
            val who=callerIdentity();val code=cloudboxRandom()
            db.transaction { c ->
                c.update("DELETE FROM cloudbox_codes WHERE expires_at<=now() OR user_id=?",who.userId)
                c.update("DELETE FROM cloudbox_grants WHERE expires_at<=now()")
                c.update("INSERT INTO cloudbox_codes(hash,user_id,session_id,challenge,redirect_uri,scope,expires_at) VALUES (?,?,?,?,?,?,now()+interval '5 minutes')",cloudboxHash(code),who.userId,who.sessionId,v("code_challenge"),callback,scope.sorted().joinToString(" "))
            }
            call.respond(buildJsonObject {put("redirect_uri",callback+"?"+listOf("code" to code,"state" to v("state")).formUrlEncode())})
        }
        delete("/v1/cloudbox/grants") {
            db.transaction {c-> c.update("DELETE FROM cloudbox_grants WHERE user_id=?",callerIdentity().userId)}
            call.respond(HttpStatusCode.NoContent)
        }
    }
    post("/v1/cloudbox/token") {
        if(callback==null)throw AppException.NotFound("Интеграция не настроена")
        val p=call.receiveParameters();val verifier=p["code_verifier"].orEmpty();val code=p["code"].orEmpty()
        if(p["client_id"]!="cloudbox" || p["redirect_uri"]!=callback || p["grant_type"]!="authorization_code" || !pkceValue.matches(code) || !pkceValue.matches(verifier)) throw AppException.BadRequest("Неверный запрос")
        val token="mcb_"+cloudboxRandom()
        val scope=db.transaction {c ->
            val g=c.queryOne("DELETE FROM cloudbox_codes WHERE hash=? AND challenge=? AND redirect_uri=? AND expires_at>now() RETURNING user_id,session_id,scope",cloudboxHash(code),cloudboxHash(verifier),callback) {
                CloudboxGrant(it.getObject(1,UUID::class.java),it.getObject(2,UUID::class.java),it.getString(3).split(" ").toSet())
            }?:throw AppException.Unauthorized()
            if(!c.accountSessionAllowed(g.user,g.session))throw AppException.Unauthorized()
            val s=g.scope.sorted().joinToString(" ")
            c.update("DELETE FROM cloudbox_grants WHERE user_id=?",g.user)
            c.update("INSERT INTO cloudbox_grants(hash,user_id,session_id,scope,expires_at) VALUES(?,?,?,?,now()+interval '30 days')",cloudboxHash(token),g.user,g.session,s)
            s
        }
        call.response.headers.append("Cache-Control","no-store")
        call.respond(buildJsonObject {put("access_token",token);put("token_type","Bearer");put("expires_in",2592000);put("scope",scope)})
    }
    route("/v1/cloudbox") {
        get("/me") {
            val g=grant(bearer(),"contacts")
            call.respond(db.readOnly {c->c.queryOne("SELECT id,display_name FROM users WHERE id=?",g.user) {buildJsonObject {put("id",it.getString(1));put("name",it.getString(2))}}!!})
        }
        get("/contacts") {
            val g=grant(bearer(),"contacts")
            call.respond(db.readOnly {c->c.query("SELECT id,name,phone,email FROM cloud_contacts WHERE owner_id=? ORDER BY name,id LIMIT 10000",g.user) {
                buildJsonObject {put("id",it.getString(1));put("name",it.getString(2));put("phone",it.getString(3));put("email",it.getString(4))}
            }})
        }
        delete("/connection") {
            val token=bearer();grant(token,"contacts")
            db.transaction {c->c.update("DELETE FROM cloudbox_grants WHERE hash=?",cloudboxHash(token))}
            call.respond(HttpStatusCode.NoContent)
        }
        get("/conversations") {val g=grant(bearer(),"messages");call.respond(conversations.list(g.user,200))}
        get("/conversations/{id}/messages") {
            val g=grant(bearer(),"messages");val id=call.parameters["id"]?.toUuidOrNull()?:throw AppException.BadRequest("Неверный чат")
            call.respond(messages.history(g.user,id,call.request.queryParameters["beforeSeq"]?.toLongOrNull(),null,50))
        }
        post("/conversations/{id}/messages") {
            val g=grant(bearer(),"messages");val id=call.parameters["id"]?.toUuidOrNull()?:throw AppException.BadRequest("Неверный чат")
            val body=call.receive<SendMessageRequest>()
            if(body.type!="TEXT" || body.attachmentIds.isNotEmpty() || body.replyToId!=null)throw AppException.BadRequest("Поддерживаются текстовые сообщения")
            call.respond(messages.send(g.user,id,body).message)
        }
        get("/events") {
            val token=bearer();val g=grant(token,"messages")
            call.response.headers.append("Cache-Control","no-store");call.response.headers.append("X-Accel-Buffering","no")
            call.respondTextWriter(ContentType.Text.EventStream) {
                val session=ClientSession(UUID.randomUUID(),g.user);hub.register(session)
                try {
                    write("event: change\ndata: {}\n\n");flush()
                    while(true) {
                        val event=withTimeoutOrNull(5000) {session.outgoing.receive()}
                        grant(token,"messages") // revoke closes even an idle stream
                        write(if(event==null) ": heartbeat\n\n" else "event: change\ndata: {}\n\n");flush()
                    }
                } finally {hub.unregister(session)}
            }
        }
    }
}
