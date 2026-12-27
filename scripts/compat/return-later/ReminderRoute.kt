package com.mango.backend.messaging

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.AppException
import com.mango.backend.common.toUuidOrNull
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.put

/** Additional route for the deployment that also supports topics and temporary messages. */
fun Route.registerReturnLater(conversations: ConversationService) {
    authenticate(JWT_AUTH) {
        put("/v1/conversations/{conversationId}/return-later") {
            val caller = callerIdentity()
            val body = call.receive<ReturnLaterRequest>()
            val id = call.parameters["conversationId"]?.toUuidOrNull()
                ?: throw AppException.BadRequest("Некорректный идентификатор в пути")
            call.respond(conversations.setReturnLater(caller.userId, id, body.returnLater))
        }
    }
}
