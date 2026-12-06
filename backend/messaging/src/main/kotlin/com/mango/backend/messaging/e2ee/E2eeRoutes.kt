package com.mango.backend.messaging.e2ee

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.AppException
import com.mango.backend.common.toUuidOrNull
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import java.util.UUID

/** Explicitly opt-in staging API; it does not declare production chats encrypted. */
fun Route.e2eeRoutes(relay: E2eeRelay) {
    fun RoutingContext.id(name: String): UUID = call.parameters[name]?.toUuidOrNull() ?: throw AppException.BadRequest("Некорректный идентификатор")
    fun RoutingContext.device(): UUID = call.request.queryParameters["deviceId"]?.toUuidOrNull() ?: throw AppException.BadRequest("Укажите устройство")
    suspend fun RoutingContext.bound(value:UUID):UUID {
        val caller=callerIdentity()
        relay.requireSessionDevice(caller.userId,caller.sessionId,value)
        return value
    }
    authenticate(JWT_AUTH) {
        route("/v1/e2ee") {
            get("/session-challenge") {val c=callerIdentity();call.respond(relay.sessionChallenge(c.userId,c.sessionId))}
            post("/devices") {val c=callerIdentity();call.respond(relay.register(c.userId,c.sessionId,call.receive()))}
            get("/devices") {call.respond(relay.accountDevices(callerIdentity().userId))}
            post("/devices/{deviceId}/revoke") {
                val body=call.receive<E2eeBootstrap>()
                val actor=body.deviceId.toUuidOrNull() ?: throw AppException.BadRequest("Некорректное устройство")
                call.respond(relay.revoke(callerIdentity().userId,bound(actor),id("deviceId")))
            }
            post("/devices/{deviceId}/packages") {call.respond(relay.publishPackage(callerIdentity().userId,bound(id("deviceId")),call.receive()))}
            route("/conversations/{groupId}") {
                get("/status") {call.respond(relay.status(callerIdentity().userId,id("groupId"),bound(device())))}
                get("/legacy-snapshot") {call.respond(relay.legacySnapshot(callerIdentity().userId,id("groupId"),bound(device())))}
                get("/legacy-page") {
                    val after=call.request.queryParameters["after"]?.let {it.toLongOrNull() ?: throw AppException.BadRequest("Некорректная позиция")}?:0L
                    val revision=call.request.queryParameters["revision"]?.let {it.toLongOrNull() ?: throw AppException.BadRequest("Некорректная версия")}
                    call.respond(relay.legacyPage(callerIdentity().userId,id("groupId"),bound(device()),after,revision))
                }
                get("/devices") {call.respond(relay.devices(callerIdentity().userId,id("groupId")))}
                post("/packages/{targetId}/claim") {
                    val raw=call.request.queryParameters["operationId"]
                    val operation=if(raw==null) UUID.randomUUID() else raw.toUuidOrNull() ?: throw AppException.BadRequest("Некорректная операция")
                    call.respond(relay.claimPackage(callerIdentity().userId,id("groupId"),bound(device()),id("targetId"),operation))
                }
                post("/bootstrap") {
                    val body=call.receive<E2eeBootstrap>()
                    val dev=body.deviceId.toUuidOrNull() ?: throw AppException.BadRequest("Некорректное устройство")
                    call.respond(relay.bootstrap(callerIdentity().userId,id("groupId"),bound(dev)))
                }
                post("/events") {
                    val body=call.receive<E2eeRelayRequest>()
                    bound(body.deviceId.toUuidOrNull() ?: throw AppException.BadRequest("Некорректное устройство"))
                    call.respond(relay.deliver(callerIdentity().userId,id("groupId"),body))
                }
                get("/events") {
                    val after=call.request.queryParameters["after"]?.toLongOrNull() ?: 0L
                    call.respond(relay.events(callerIdentity().userId,id("groupId"),bound(device()),after))
                }
                put("/blobs/{blobId}") {
                    val body=call.receive<E2eeBlobRequest>()
                    bound(body.deviceId.toUuidOrNull() ?: throw AppException.BadRequest("Некорректное устройство"))
                    call.respond(HttpStatusCode.OK,relay.upload(callerIdentity().userId,id("groupId"),id("blobId"),body))
                }
                get("/blobs/{blobId}") {call.respond(relay.download(callerIdentity().userId,id("groupId"),bound(device()),id("blobId")))}
            }
        }
    }
}
