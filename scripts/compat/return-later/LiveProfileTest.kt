package com.mango.backend.app

import com.mango.backend.auth.CurrentUserResponse
import com.mango.backend.messaging.*
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import java.util.UUID
import kotlin.test.*
import kotlinx.serialization.json.*

class LiveProfileTest : IntegrationTestBase() {
    @BeforeTest fun reset() = resetDatabase()

    @Test fun topicsAndTemporaryMessagesCoexistWithReminders() = withApp { client ->
        val user = client.newUser("owner@example.test", "owner")
        val peer = client.newUser("peer@example.test", "peer")
        val peerId = client.get("/v1/users/me") { bearerAuth(peer.accessToken) }.body<CurrentUserResponse>().id
        val room = client.post("/v1/conversations") {
            bearerAuth(user.accessToken)
            contentType(ContentType.Application.Json)
            setBody(CreateConversationRequest(type = "GROUP", memberIds = listOf(peerId), title = "Общий чат"))
        }.body<ConversationDto>()
        val path = "/v1/conversations/" + room.id
        val topic = client.post("$path/topics") {
            bearerAuth(user.accessToken)
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("title", "Новости") })
        }.body<JsonObject>()
        val topicId = UUID.fromString(topic.getValue("id").jsonPrimitive.content)
        val timed = client.post("$path/temporary?seconds=3600") {
            bearerAuth(user.accessToken)
            contentType(ContentType.Application.Json)
            setBody(SendMessageRequest(clientMsgId = "timed-1", body = "Временное сообщение"))
        }.body<MessageDto>()
        assertNotNull(timed.expiresAt)
        val sent = client.post("$path/messages") {
            bearerAuth(user.accessToken)
            contentType(ContentType.Application.Json)
            setBody(SendMessageRequest(clientMsgId = "topic-1", body = "В теме", topicId = topicId))
        }.body<MessageDto>()
        assertEquals(topicId, sent.topicId)
        val before = client.get(path) { bearerAuth(peer.accessToken) }.body<ConversationDto>()
        val after = client.put("$path/return-later") {
            bearerAuth(peer.accessToken)
            contentType(ContentType.Application.Json)
            setBody(ReturnLaterRequest(true))
        }.body<ConversationDto>()
        assertEquals(before.copy(returnLater = true), after)
        assertFalse(client.get(path) { bearerAuth(user.accessToken) }.body<ConversationDto>().returnLater)
        val general = client.get("$path/messages") { bearerAuth(peer.accessToken) }.body<MessagesResponse>()
        assertEquals(timed.expiresAt, general.items.single { it.id == timed.id }.expiresAt)
        val specific = client.get("$path/messages?topicId=$topicId") { bearerAuth(peer.accessToken) }.body<MessagesResponse>()
        assertEquals(listOf(sent.id), specific.items.map { it.id })
        val folders = client.get("/v1/chat-folders") { bearerAuth(peer.accessToken) }
        assertEquals(HttpStatusCode.OK, folders.status)
        val script = client.get("/web/workspace.js").bodyAsText()
        assertTrue(script.contains("return-later") && script.contains("/chat-folders") && script.contains("mangoMessageExtra"))
        val style = client.get("/web/workspace.css").bodyAsText()
        assertTrue(style.contains(".chat-reminder") && style.contains(".topic-tools"))
    }
}
