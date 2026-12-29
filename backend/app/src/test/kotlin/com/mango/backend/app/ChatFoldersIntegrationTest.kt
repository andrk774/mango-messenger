package com.mango.backend.app

import com.mango.backend.messaging.ConversationDto
import com.mango.backend.messaging.CreateConversationRequest
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class ChatFoldersIntegrationTest : IntegrationTestBase() {
    @Test fun `folder rules are private versioned and limited to memberships`() = withApp { client ->
        resetDatabase()
        val a = client.newUser("folders-a@example.test", "folders_a").accessToken
        val b = client.newUser("folders-b@example.test", "folders_b").accessToken
        val c = client.newUser("folders-c@example.test", "folders_c").accessToken
        val peer: JsonObject = client.get("/v1/users/me") { bearerAuth(b) }.body()
        val chat: ConversationDto = client.post("/v1/conversations") {
            bearerAuth(a)
            contentType(ContentType.Application.Json)
            setBody(CreateConversationRequest("GROUP", listOf(UUID.fromString(peer.getValue("id").jsonPrimitive.content)), "Group"))
        }.body()
        val path = "/v1/chat-folders"
        val folder = "$path/${UUID.randomUUID()}"
        suspend fun list(token: String) = client.get(path) { bearerAuth(token) }
            .body<JsonObject>().getValue("items").jsonArray
        suspend fun save(token: String, version: Int, title: String = "Проекты", id: String = chat.id.toString()) =
            client.put(folder) {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject {
                    put("title", title)
                    put("rule", "unread")
                    put("version", version)
                    putJsonArray("include") { add(id) }
                })
            }.status
        suspend fun remove(token: String, version: Int) = client.delete("$folder?version=$version") { bearerAuth(token) }.status

        assertEquals(HttpStatusCode.Unauthorized, client.get(path).status)
        assertEquals(HttpStatusCode.BadRequest, save(c, 0))
        assertTrue(list(c).isEmpty())
        assertEquals(HttpStatusCode.BadRequest, save(a, 0, "  "))
        assertEquals(HttpStatusCode.BadRequest, save(a, 0, "x\u202eabc"))
        assertEquals(HttpStatusCode.OK, save(a, 0))
        assertTrue(list(b).isEmpty())
        assertEquals(HttpStatusCode.Conflict, save(b, 1))
        assertEquals(HttpStatusCode.Conflict, remove(b, 1))
        assertEquals(HttpStatusCode.OK, save(a, 1, "Команда"))
        assertEquals(HttpStatusCode.Conflict, save(a, 1))
        assertEquals(HttpStatusCode.Conflict, remove(a, 1))
        assertEquals(HttpStatusCode.BadRequest, save(a, 2, id = UUID.randomUUID().toString()))
        val current = list(a).single().jsonObject
        assertEquals(2, current.getValue("version").jsonPrimitive.int)
        assertEquals("Команда", current.getValue("title").jsonPrimitive.content)
        assertEquals(chat.id.toString(), current.getValue("include").jsonArray.single().jsonPrimitive.content)
        assertEquals(HttpStatusCode.OK, remove(a, 2))
        assertTrue(list(a).isEmpty())
        assertEquals(HttpStatusCode.OK, client.get("/v1/conversations/${chat.id}") { bearerAuth(a) }.status)
    }
}
