package com.mango.backend.app

import com.mango.backend.auth.CurrentUserResponse
import com.mango.backend.common.InMemoryRateLimiter
import com.mango.backend.common.RateLimits
import com.mango.backend.messaging.ConversationDto
import com.mango.backend.messaging.CreateConversationRequest
import com.mango.backend.messaging.MessagesResponse
import com.mango.backend.messaging.SendMessageRequest
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MessageRateLimitIntegrationTest : IntegrationTestBase() {
    @BeforeEach
    fun cleanup() = resetDatabase()

    @Test
    fun `send quota is per user preserves retries and resets without creating rejected messages`() =
        withApp(InMemoryRateLimiter(time)) { client ->
            val alice = client.newUser("alice@example.test", "alice")
            val bob = client.newUser("bob@example.test", "bob")
            val bobUser: CurrentUserResponse = client.get("/v1/users/me") { bearerAuth(bob.accessToken) }.body()
            suspend fun create(type: String): ConversationDto = client.post("/v1/conversations") {
                bearerAuth(alice.accessToken)
                contentType(ContentType.Application.Json)
                setBody(CreateConversationRequest(type = type, title = "Quota test", memberIds = listOf(bobUser.id)))
            }.body()
            val direct = create("DIRECT")
            val group = create("GROUP")
            suspend fun send(token: String, id: String, chat: ConversationDto = direct) =
                client.post("/v1/conversations/${chat.id}/messages") {
                    bearerAuth(token)
                    contentType(ContentType.Application.Json)
                    setBody(SendMessageRequest(clientMsgId = id, body = "Message $id"))
                }
            repeat(RateLimits.MESSAGE_SEND_LIMIT) { index ->
                assertEquals(HttpStatusCode.Created, send(alice.accessToken, "accepted-$index").status)
            }
            val blocked = send(alice.accessToken, "blocked")
            assertEquals(HttpStatusCode.TooManyRequests, blocked.status)
            val retryAfter = assertNotNull(blocked.headers[HttpHeaders.RetryAfter]).toLong()
            assertTrue(retryAfter in 1..RateLimits.MESSAGE_SEND_WINDOW.seconds)
            // Changing chats must not bypass the user-wide limit.
            assertEquals(HttpStatusCode.TooManyRequests, send(alice.accessToken, "other-chat", group).status)
            assertEquals(HttpStatusCode.OK, send(alice.accessToken, "accepted-0").status)
            assertEquals(HttpStatusCode.Created, send(bob.accessToken, "independent-user").status)
            val history: MessagesResponse = client.get("/v1/conversations/${direct.id}/messages?limit=200") {
                bearerAuth(bob.accessToken)
            }.body()
            assertEquals(RateLimits.MESSAGE_SEND_LIMIT + 1, history.items.size)
            assertTrue(history.items.none { it.clientMsgId == "blocked" })
            time.advance(RateLimits.MESSAGE_SEND_WINDOW.toMillis() + 1)
            assertEquals(HttpStatusCode.Created, send(alice.accessToken, "blocked").status)
        }
}
