package com.mango.backend.auth

import com.mango.backend.common.AppException
import com.mango.backend.common.FederatedAuthConfig
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.server.request.receive
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.userAgent
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.*
import io.ktor.server.auth.authenticate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

@Serializable private data class LinkRequest(val password: String)
@Serializable private data class MobileExchangeRequest(val code: String, val verifier: String)
@Serializable private data class FederationOptions(val mode: String, val localLogin: Boolean,
    val mango: Boolean, val custom: Boolean, val autoLogin: Boolean, val accountLinking: Boolean)

/** Short-lived, single-use transactions. Restart deliberately invalidates pending logins. */
class FederatedBrowserFlow {
    data class Pending(val provider: String, val binding: String, val nonce: String, val verifier: String,
        val expires: Instant = Instant.now().plusSeconds(300), val identity: OidcClient.Identity? = null, val linkUser: java.util.UUID? = null, val linkSession: java.util.UUID? = null, val started: Instant = Instant.now(), val mobileChallenge: String? = null, val mobileState: String? = null)
    private val pending = ConcurrentHashMap<String, Pending>()
    @Synchronized fun put(value: Pending): String {
        pending.entries.removeIf { it.value.expires.isBefore(Instant.now()) }
        if (pending.size >= 1000) throw AppException.Forbidden("Too many pending logins; try later")
        return OidcClient.random().also { pending[it] = value }
    }
    fun take(state: String, binding: String?, provider: String): Pending {
        // Do not consume a valid transaction for an unrelated browser or provider.
        val p = pending[state] ?: throw AppException.Unauthorized("Login expired; start again")
        if (binding == null || p.binding != binding || p.provider != provider || p.expires.isBefore(Instant.now()))
            throw AppException.Unauthorized("Login expired; start again")
        if (!pending.remove(state, p)) throw AppException.Unauthorized("Login already used")
        return p
    }
}

fun Route.federatedAuthRoutes(config: FederatedAuthConfig, service: AuthService) {
    val flow = FederatedBrowserFlow()
    val mobileCodes = MobileLoginCodes()
    post("/v1/auth/mobile/exchange") {
        val request = call.receive<MobileExchangeRequest>()
        if (request.code.length != 43 || request.verifier.length !in 43..128) throw AppException.BadRequest("Invalid login proof")
        val refresh = mobileCodes.redeem(request.code, request.verifier)
        // Normal rotation also checks session revocation and account state.
        val result = service.refresh(refresh, call.clientIp(), call.request.userAgent())
        call.response.headers.append("Cache-Control", "no-store")
        call.respond(result.toResponse())
    }
    val providers = mapOf("mango" to config.mango, "custom" to config.custom)
    val cookieName = "__Host-messenger_oidc"
    fun callback(provider: String) = "${config.publicOrigin}/v1/auth/oidc/$provider/callback"
    get("/v1/auth/options") {
        call.response.headers.append("Cache-Control", "no-store")
        call.respond(FederationOptions(config.mode.name.lowercase(), config.localLoginAllowed,
            config.mango != null, config.custom != null, config.autoLogin, config.accountLinking))
    }
    authenticate(JWT_AUTH) { get("/v1/auth/session-provider") { call.respond(mapOf("provider" to (service.sessionProvider(callerIdentity().sessionId) ?: "local"))) } }
    route("/v1/auth/oidc/{provider}") {
        post("/backchannel-logout") {
            val name = call.parameters["provider"] ?: throw AppException.BadRequest("Unknown provider")
            val provider = providers[name] ?: throw AppException.Forbidden("Provider disabled")
            val form = call.receiveParameters()
            if (form.getAll("logout_token")?.size != 1) throw AppException.BadRequest("Invalid logout token")
            val event = try { withContext(Dispatchers.IO) { OidcClient(provider).logoutToken(form["logout_token"]!!) } }
                catch (_: Exception) { throw AppException.BadRequest("Invalid logout token") }
            service.federatedLogout(name,event)
            call.response.headers.append("Cache-Control","no-store")
            call.respond(io.ktor.http.HttpStatusCode.OK)
        }
        authenticate(JWT_AUTH) {
            post("/link") {
                if (!config.accountLinking || !browserSession()) throw AppException.Forbidden("Linking unavailable")
                val name = call.parameters["provider"] ?: throw AppException.BadRequest("Unknown provider")
                val provider = providers[name] ?: throw AppException.Forbidden("Provider disabled")
                val caller = callerIdentity()
                service.proveLink(caller.userId,caller.sessionId,call.receive<LinkRequest>().password)
                val p = FederatedBrowserFlow.Pending(name,OidcClient.random(),OidcClient.random(),OidcClient.random(),linkUser=caller.userId,linkSession=caller.sessionId)
                val state = flow.put(p)
                val target = withContext(Dispatchers.IO) { OidcClient(provider).authorize(callback(name),state,p.nonce,p.verifier,true) }
                call.response.cookies.append(Cookie(cookieName,p.binding,path="/",secure=true,httpOnly=true,maxAge=300,extensions=mapOf("SameSite" to "Lax")))
                call.response.headers.append("Cache-Control","no-store")
                call.respond(mapOf("redirect" to target))
            }
            post("/logout") {
                if (!browserSession()) throw AppException.Forbidden("Browser session required")
                val name = call.parameters["provider"] ?: throw AppException.BadRequest("Unknown provider")
                val provider = providers[name] ?: throw AppException.Forbidden("Provider disabled")
                val caller = callerIdentity()
                if (service.sessionProvider(caller.sessionId) != name) throw AppException.Forbidden("Wrong session provider")
                // Always terminate the local session even when provider discovery is unavailable.
                service.logout(caller.sessionId)
                clearBrowserSession()
                val target = runCatching { withContext(Dispatchers.IO) { OidcClient(provider).logoutTarget("${config.publicOrigin}/web/") } }.getOrNull()
                call.respond(mapOf("redirect" to (target ?: "/web/")))
            }
        }
        get("/start") {
            val name = call.parameters["provider"] ?: throw AppException.BadRequest("Unknown provider")
            val provider = providers[name] ?: throw AppException.Forbidden("Provider disabled")
            val query = call.request.queryParameters
            val challenge = query["mobile_challenge"]
            val clientState = query["mobile_state"]
            if (challenge != null || clientState != null) {
                if (name != "mango" || query.getAll("mobile_challenge")?.size != 1 || query.getAll("mobile_state")?.size != 1 ||
                    challenge?.matches(Regex("[A-Za-z0-9_-]{43}")) != true || clientState?.matches(Regex("[A-Za-z0-9_-]{43,128}")) != true)
                    throw AppException.BadRequest("Invalid mobile login")
            }
            val p = FederatedBrowserFlow.Pending(name, OidcClient.random(), OidcClient.random(), OidcClient.random(), mobileChallenge=challenge, mobileState=clientState)
            val state = flow.put(p)
            val target = try { withContext(Dispatchers.IO) { OidcClient(provider).authorize(callback(name), state, p.nonce, p.verifier) } }
                catch (_: Exception) { throw AppException.BadRequest("Identity provider unavailable. Try again later.") }
            call.response.headers.append("Cache-Control", "no-store")
            call.response.cookies.append(Cookie(cookieName, p.binding, path="/", secure=true, httpOnly=true,
                maxAge=300, extensions=mapOf("SameSite" to "Lax")))
            call.respondRedirect(target)
        }
        get("/callback") {
            val name = call.parameters["provider"] ?: throw AppException.BadRequest("Unknown provider")
            val provider = providers[name] ?: throw AppException.Forbidden("Provider disabled")
            val query = call.request.queryParameters
            if (query.getAll("state")?.size != 1 || query.getAll("code")?.size != 1 || query["error"] != null)
                throw AppException.Unauthorized("Identity provider sign-in failed")
            val p = flow.take(query["state"]!!, call.request.cookies[cookieName], name)
            val identity = try { withContext(Dispatchers.IO) { OidcClient(provider).redeem(callback(name), query["code"]!!, p.nonce, p.verifier) } }
                catch (_: Exception) { throw AppException.Unauthorized("Identity token could not be validated") }
            if (p.linkUser != null && p.linkSession != null) {
                val authenticated = identity.authTime ?: throw AppException.Unauthorized("Fresh provider authentication required")
                if (authenticated.isBefore(p.started.minusSeconds(30)) || authenticated.isAfter(Instant.now().plusSeconds(30))) throw AppException.Unauthorized("Fresh provider authentication required")
                service.linkIdentity(p.linkUser,p.linkSession,name,identity)
                call.response.cookies.append(Cookie(cookieName,"",path="/",secure=true,httpOnly=true,maxAge=0))
                call.respondRedirect("/web/?identity_linked=1")
                return@get
            }
            val result = service.federatedLogin(name, identity)
            call.response.headers.append("Cache-Control", "no-store")
            if (result != null) {
                if (p.mobileChallenge != null) {
                    val code = mobileCodes.issue(p.mobileChallenge, result.refreshToken)
                    call.response.cookies.append(Cookie(cookieName, "", path="/", secure=true, httpOnly=true, maxAge=0))
                    call.response.headers.append("Referrer-Policy", "no-referrer")
                    call.respondRedirect("com.mango.messenger://login?code=$code&state=${p.mobileState}")
                    return@get
                }
                setBrowserSession(result.refreshToken, result.refreshExpiresAt)
                call.response.cookies.append(Cookie(cookieName, "", path="/", secure=true, httpOnly=true, maxAge=0))
                call.respondRedirect("/web/")
            } else {
                if (!identity.emailVerified || identity.email.isNullOrBlank()) throw AppException.Forbidden("Provider must supply a verified email")
                val ticket = flow.put(p.copy(identity=identity))
                call.response.headers.append("Referrer-Policy", "strict-origin", safeOnly = false)
                call.respondText("""<!doctype html><html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Mango — новый профиль</title>
                    <h1>Создать профиль Messenger</h1><p>Будет создан новый профиль. Совпадение почты не связывает существующий аккаунт.</p>
                    <form method="post" action="/v1/auth/oidc/$name/enroll"><input type="hidden" name="ticket" value="$ticket">
                    <label>Имя пользователя <input name="username" pattern="[A-Za-z0-9_]{3,32}" maxlength="32" required></label>
                    <label>Отображаемое имя <input name="displayName" maxlength="80" required></label><button>Создать профиль</button></form><a href="/web/">Отмена</a></html>""", ContentType.Text.Html)
            }
        }
        post("/enroll") {
            val name = call.parameters["provider"] ?: throw AppException.BadRequest("Unknown provider")
            if (providers[name] == null) throw AppException.Forbidden("Provider disabled")
            if (call.request.headers["Origin"] != config.publicOrigin.toString()) throw AppException.Forbidden("Same-origin enrollment required")
            val form = call.receiveParameters()
            val p = flow.take(form["ticket"].orEmpty(), call.request.cookies[cookieName], name)
            val identity = p.identity ?: throw AppException.Unauthorized()
            val result = service.federatedLogin(name, identity, form["username"].orEmpty(), form["displayName"].orEmpty()) ?: throw AppException.Unauthorized()
            call.response.headers.append("Cache-Control", "no-store")
            if (p.mobileChallenge != null) {
                val code = mobileCodes.issue(p.mobileChallenge, result.refreshToken)
                call.response.cookies.append(Cookie(cookieName, "", path="/", secure=true, httpOnly=true, maxAge=0))
                call.response.headers.append("Referrer-Policy", "no-referrer")
                call.respondRedirect("com.mango.messenger://login?code=$code&state=${p.mobileState}")
                return@post
            }
            setBrowserSession(result.refreshToken, result.refreshExpiresAt)
            call.response.cookies.append(Cookie(cookieName, "", path="/", secure=true, httpOnly=true, maxAge=0))
            call.respondRedirect("/web/")
        }
    }
}
