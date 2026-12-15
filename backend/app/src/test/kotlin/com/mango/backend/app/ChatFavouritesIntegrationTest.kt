package com.mango.backend.app

import com.mango.backend.messaging.*
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class ChatFavouritesIntegrationTest : IntegrationTestBase() {
    @Test fun `favourites are private durable idempotent membership preferences`() = withApp { client ->
        resetDatabase()
        val alice = client.newUser("fav-a@example.test", "fav_a")
        val bob = client.newUser("fav-b@example.test", "fav_b")
        val outsider = client.newUser("fav-o@example.test", "fav_o")
        val bobProfile: JsonObject = client.get("/v1/users/me") { bearerAuth(bob.accessToken) }.body()
        val chat: ConversationDto = client.post("/v1/conversations") {
            bearerAuth(alice.accessToken); contentType(ContentType.Application.Json)
            setBody(CreateConversationRequest("GROUP", listOf(java.util.UUID.fromString(bobProfile["id"]!!.jsonPrimitive.content)), "Favourite test"))
        }.body()
        suspend fun mark(value: Boolean, token: String = alice.accessToken) = client.put("/v1/conversations/${chat.id}/favourite") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody(FavouriteRequest(value))
        }
        fun eventCount(): Long = postgres.createConnection("").use { c ->
            c.createStatement().use { s -> s.executeQuery("SELECT count(*) FROM sync_events").use { rs -> rs.next(); rs.getLong(1) } }
        }
        val before = eventCount()
        assertEquals(HttpStatusCode.Forbidden, mark(true, outsider.accessToken).status)
        assertEquals(before, eventCount())
        val saved: ConversationDto = mark(true).body()
        assertTrue(saved.isFavourite)
        assertEquals(chat.updatedAt, saved.updatedAt) // Does not reorder everyone else's chats.
        assertEquals(before + 1, eventCount()) // Only the actor receives an event.
        assertTrue(mark(true).body<ConversationDto>().isFavourite)
        assertEquals(before + 1, eventCount())
        val bobView: ConversationDto = client.get("/v1/conversations/${chat.id}") { bearerAuth(bob.accessToken) }.body()
        assertFalse(bobView.isFavourite)
        val secondSession: com.mango.backend.auth.TokenPairResponse = client.post("/v1/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(com.mango.backend.auth.LoginRequest("fav-a@example.test", "ТестовыйПароль-2026"))
        }.body()
        val restored: ConversationsResponse = client.get("/v1/conversations") { bearerAuth(secondSession.accessToken) }.body()
        assertTrue(restored.items.single().isFavourite)
        suspend fun organize(folder: String, archived: Boolean, token: String = alice.accessToken) =
            client.put("/v1/conversations/${chat.id}/organization") {
                bearerAuth(token); contentType(ContentType.Application.Json)
                setBody(OrganizationRequest(folder, archived))
            }
        val initial = eventCount()
        val organized = organize(" Работа ", true).body<ConversationDto>()
        assertTrue(organized.isArchived && organized.isFavourite)
        assertEquals("Работа", organized.folder)
        assertEquals(organized, organize("Работа", true).body<ConversationDto>())
        assertEquals(initial + 1, eventCount())
        val synced: ConversationDto = client.get("/v1/conversations/${chat.id}") { bearerAuth(secondSession.accessToken) }.body()
        assertTrue(synced.isArchived)
        assertEquals("Работа", synced.folder)
        val separate: ConversationDto = client.get("/v1/conversations/${chat.id}") { bearerAuth(bob.accessToken) }.body()
        assertEquals("", separate.folder)
        assertFalse(separate.isArchived)
        assertEquals(HttpStatusCode.Forbidden, organize("", false, outsider.accessToken).status)
        assertEquals(HttpStatusCode.BadRequest, organize("а".repeat(41), false).status)
        assertEquals(HttpStatusCode.BadRequest, organize("а\nб", false).status)
        val cleared = organize("", false, secondSession.accessToken).body<ConversationDto>()
        assertFalse(cleared.isArchived)
        assertEquals("", cleared.folder)
        assertFalse(mark(false, secondSession.accessToken).body<ConversationDto>().isFavourite)
        assertFalse(client.get("/v1/conversations/${chat.id}") { bearerAuth(alice.accessToken) }.body<ConversationDto>().isFavourite)
        assertEquals(HttpStatusCode.BadRequest, client.put("/v1/conversations/${chat.id}/favourite") {
            bearerAuth(alice.accessToken); contentType(ContentType.Application.Json); setBody(buildJsonObject {})
        }.status)
        client.delete("/v1/conversations/${chat.id}/members/${bobProfile["id"]!!.jsonPrimitive.content}") { bearerAuth(bob.accessToken) }
        assertEquals(HttpStatusCode.Forbidden, mark(true, bob.accessToken).status)
    }
}
