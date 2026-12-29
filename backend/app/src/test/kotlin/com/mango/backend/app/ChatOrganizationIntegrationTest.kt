package com.mango.backend.app

import com.mango.backend.auth.LoginRequest
import com.mango.backend.auth.TokenPairResponse
import com.mango.backend.messaging.*
import com.mango.backend.sync.SyncResponse
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class ChatOrganizationIntegrationTest : IntegrationTestBase() {
    @Test fun `personal organization is atomic private and synced without marking messages read`() = withApp { client ->
        resetDatabase()
        val alice = client.newUser("pins-a@example.test", "pins_a").accessToken
        val bob = client.newUser("pins-b@example.test", "pins_b").accessToken
        val guest = client.newUser("pins-c@example.test", "pins_c").accessToken
        val peer: JsonObject = client.get("/v1/users/me") { bearerAuth(bob) }.body()
        val peerId = UUID.fromString(peer.getValue("id").jsonPrimitive.content)
        val chat: ConversationDto = client.post("/v1/conversations") {
            bearerAuth(alice)
            contentType(ContentType.Application.Json)
            setBody(CreateConversationRequest("GROUP", listOf(peerId), "Команда"))
        }.body()
        val url = "/v1/conversations/${chat.id}"
        suspend fun list(token: String) =
            client.get("/v1/conversations") { bearerAuth(token) }.body<ConversationsResponse>()
        suspend fun change(token: String, pinned: Boolean? = null, archived: Boolean? = null) =
            client.put("$url/organization") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody(ChatOrganizationRequest(pinned, archived))
            }

        client.post("$url/messages") {
            bearerAuth(alice)
            contentType(ContentType.Application.Json)
            setBody(SendMessageRequest("org-incoming", body = "Встречаемся завтра"))
        }
        client.put("$url/favourite") {
            bearerAuth(bob)
            contentType(ContentType.Application.Json)
            setBody(FavouriteRequest(true))
        }
        val peerBefore = list(alice)
        val before = list(bob)
        val initial = before.items.single()
        assertTrue(initial.isFavourite)
        assertEquals(1, initial.unreadCount)
        assertFalse(initial.isPinned || initial.isArchived)
        assertEquals(HttpStatusCode.Unauthorized, client.put("$url/organization").status)
        assertEquals(HttpStatusCode.Forbidden, change(guest, pinned = true).status)
        assertEquals(HttpStatusCode.BadRequest, change(bob).status)
        assertEquals(HttpStatusCode.BadRequest, change(bob, pinned = true, archived = true).status)
        val pinned = initial.copy(isPinned = true)
        repeat(2) { assertEquals(pinned, change(bob, pinned = true).body<ConversationDto>()) }
        val events = client.get("/v1/sync?since=${before.lastEventId}") { bearerAuth(bob) }.body<SyncResponse>().events
        assertEquals("CONVERSATION_UPDATED", events.single().type)
        assertTrue(events.single().payload.jsonObject.getValue("conversation").jsonObject.getValue("isPinned").jsonPrimitive.boolean)
        val archived = initial.copy(isArchived = true)
        assertEquals(archived, change(bob, archived = true).body<ConversationDto>())
        val second = client.post("/v1/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest("pins-b@example.test", "ТестовыйПароль-2026"))
        }.body<TokenPairResponse>().accessToken
        assertEquals(archived, list(second).items.single())
        assertEquals(archived, change(second, pinned = false).body<ConversationDto>())
        assertEquals(pinned, change(second, pinned = true).body<ConversationDto>())
        assertEquals(initial, change(bob, pinned = false).body<ConversationDto>())
        assertEquals(peerBefore, list(alice))
        client.delete("$url/members/$peerId") { bearerAuth(bob) }
        assertEquals(HttpStatusCode.Forbidden, change(second, archived = true).status)
    }

    @Test fun `conversation cursor includes old archived chats and resolves timestamp ties`() = withApp { client ->
        resetDatabase()
        val token = client.newUser("pages@example.test", "pages").accessToken
        // All chats share a timestamp. UUID and pin state must disambiguate page boundaries.
        postgres.createConnection("").use { c ->
            c.createStatement().use { statement ->
                statement.executeUpdate("""
                    WITH chats AS (
                        INSERT INTO conversations(id, type, title, updated_at)
                        SELECT gen_random_uuid(), 'GROUP', 'Чат ' || i, '2026-01-01 00:00:00.123456+00'
                        FROM generate_series(1,205) i
                        RETURNING id, title
                    )
                    INSERT INTO conversation_members(conversation_id, user_id, is_pinned, is_archived)
                    SELECT chats.id, users.id, chats.title = 'Чат 1', chats.title <> 'Чат 1'
                    FROM chats CROSS JOIN users
                """.trimIndent())
            }
        }
        suspend fun page(cursor: String? = null) = client.get("/v1/conversations") {
            bearerAuth(token)
            parameter("limit", 200)
            cursor?.let { parameter("cursor", it) }
        }
        val first = page().body<ConversationsResponse>()
        assertEquals(200, first.items.size)
        assertTrue(first.items.first().isPinned)
        val second = page(assertNotNull(first.nextCursor)).body<ConversationsResponse>()
        assertNull(second.nextCursor)
        assertEquals(5, second.items.size)
        assertTrue(second.items.all { it.isArchived })
        assertEquals(205, (first.items + second.items).map { it.id }.distinct().size)
        assertEquals(HttpStatusCode.BadRequest, page("bad").status)
    }
}
