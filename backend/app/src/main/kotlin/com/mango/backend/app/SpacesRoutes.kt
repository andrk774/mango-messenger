package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import java.sql.SQLException
import java.time.Duration
import java.time.Instant

/** User identity and TURN credentials are never taken from a request body. */
internal fun Route.spaceRoutes(db:Database, limiter:RateLimiter, settings:CallSettingsStore?) {
    authenticate(JWT_AUTH) {
        post("/v1/spaces") {
            val uid = callerIdentity().userId
            val quota = limiter.acquire("spaces:$uid",360,Duration.ofMinutes(1))
            if (!quota.allowed) throw AppException.RateLimited(quota.retryAfterSeconds)
            val payload = call.receive<JsonObject>()
            val text = payload.toString()
            if (text.length > 50000) throw AppException.BadRequest("Слишком большой запрос")
            val result = try {
                db.transaction { connection ->
                    connection.queryOne("SELECT hub_run(?,?::jsonb)::text",uid,text) { kotlinx.serialization.json.Json.parseToJsonElement(it.getString(1)).jsonObject }!!
                }
            } catch(e:SQLException) {
                if (e.sqlState=="P7001") throw AppException.Forbidden(e.message.orEmpty().lineSequence().first().removePrefix("ERROR: ").take(150))
                if (e.sqlState=="23505") throw AppException.BadRequest("Такое название уже занято")
                if (e.sqlState?.take(2) in listOf("22","23")) throw AppException.BadRequest("Проверьте введённые данные")
                throw e
            }
            call.response.headers.append("Cache-Control","no-store")
            if (payload["op"]?.jsonPrimitive?.content=="connect") {
                val config=settings?.current() ?: CallConfig.load()
                val servers=turnIce(config.turnUrls,config.turnSecret,uid.toString(),Instant.now())
                call.respond(buildJsonObject {
                    result.forEach { (key,value) -> put(key,value) }
                    put("iceServers",servers)
                    put("relayOnly",config.relayOnly)
                })
            } else call.respond(result)
        }
    }
}
