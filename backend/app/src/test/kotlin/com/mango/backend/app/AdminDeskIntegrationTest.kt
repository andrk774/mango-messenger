package com.mango.backend.app

import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.*

class AdminDeskIntegrationTest : IntegrationTestBase() {
    @BeforeEach fun clean() = resetDatabase()

    @Test fun deskSeparatesAccessAndRechecksRevocation() = withApp { client ->
        val user = client.newUser("desk@example.test", "deskviewer")
        val base = "/v1/admin/desk"
        suspend fun home() = client.get(base) { bearerAuth(user.accessToken) }
        suspend fun search(section: String) = client.post("$base/$section") {
            bearerAuth(user.accessToken)
            contentType(ContentType.Application.Json)
            setBody("""{"q":"","offset":0,"order":"new","filter":"ALL"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, client.get(base).status)
        assertEquals(HttpStatusCode.Forbidden, home().status)
        postgres.createConnection("").use { c ->
            for (role in listOf("ANALYST", "MANAGER", "MODERATOR", "ADMIN", "BOARD", "OWNER")) {
                c.prepareStatement("""INSERT INTO service_admins(user_id,role) SELECT id,? FROM users
                    WHERE username='deskviewer' ON CONFLICT(user_id) DO UPDATE SET role=EXCLUDED.role""").use {
                    it.setString(1, role)
                    it.executeUpdate()
                }
                val res = home()
                assertEquals(HttpStatusCode.OK, res.status)
                assertTrue(res.headers[HttpHeaders.CacheControl].orEmpty().contains("no-store"))
                val data = res.body<JsonObject>()
                val moderate = role in setOf("MANAGER", "MODERATOR", "ADMIN", "OWNER")
                assertEquals(role, data.getValue("role").jsonPrimitive.content)
                assertEquals(moderate, "reports" in data)
                assertEquals(moderate, "support" in data)
                assertEquals(if (role in setOf("MANAGER", "MODERATOR")) null else 14, data["daily"]?.jsonArray?.size)
                assertEquals(0, data.getValue("community").jsonObject.getValue("voice").jsonPrimitive.int)
                for (section in listOf("users", "reports", "support")) {
                    assertEquals(if (moderate) HttpStatusCode.OK else HttpStatusCode.Forbidden, search(section).status)
                }
            }
            c.createStatement().use { it.executeUpdate("DELETE FROM service_admins") }
            assertEquals(HttpStatusCode.Forbidden, search("users").status)
        }
    }

    @Test fun searchFiltersBeforePaginationAndMatchesLiterally() = withApp { client ->
        val user = client.newUser("lead@example.test", "desklead")
        client.newUser("guest@example.test", "deskguest")
        assertTrue(bootstrapOwner(database, "desklead"))
        postgres.createConnection("").use { c ->
            c.createStatement().use { s ->
                s.executeUpdate("UPDATE users SET display_name='Rain_100%' WHERE username='deskguest'")
                s.executeUpdate("""INSERT INTO support_tickets(id,user_id,subject,status)
                    SELECT gen_random_uuid(), id, 'Sync issue', state FROM users,
                    unnest(array['OPEN','IN_PROGRESS','WAITING_USER','CLOSED']) state
                    WHERE username='deskguest'""")
                s.executeUpdate("""INSERT INTO user_reports(id,reporter_id,target_id,reason,status,created_at)
                    SELECT gen_random_uuid(), a.id, b.id, 'case '||n,
                        CASE WHEN n=1 THEN 'RESOLVED' ELSE 'OPEN' END, now() - n * interval '1 minute'
                    FROM users a, users b, generate_series(1,52) n
                    WHERE a.username='desklead' AND b.username='deskguest'""")
            }
        }
        suspend fun lookup(path: String, q: String, filter: String, offset: Int = 0) =
            client.post("/v1/admin/desk/$path") {
                bearerAuth(user.accessToken)
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject {
                    put("q", q)
                    put("filter", filter)
                    put("order", "new")
                    put("offset", offset)
                })
            }
        val tickets = lookup("support", "SYNC", "PENDING").body<JsonObject>()
        assertEquals(setOf("OPEN", "IN_PROGRESS"), tickets.getValue("items").jsonArray.map {
            it.jsonObject.getValue("status").jsonPrimitive.content
        }.toSet())
        assertEquals(4, tickets.getValue("counts").jsonObject.size)
        assertEquals("deskguest", lookup("support", "deskguest", "CLOSED").body<JsonObject>()
            .getValue("items").jsonArray.single().jsonObject.getValue("author").jsonPrimitive.content)
        val first = lookup("reports", "deskguest", "PENDING").body<JsonObject>()
        assertTrue(first.getValue("hasMore").jsonPrimitive.boolean)
        assertEquals(50, first.getValue("items").jsonArray.size)
        assertEquals(51, first.getValue("counts").jsonObject.getValue("OPEN").jsonPrimitive.int)
        val last = lookup("reports", "deskguest", "PENDING", 50).body<JsonObject>()
        assertFalse(last.getValue("hasMore").jsonPrimitive.boolean)
        assertEquals("case 52", last.getValue("items").jsonArray.single().jsonObject.getValue("reason").jsonPrimitive.content)
        val matches = lookup("users", "rAIN_100%", "ALL").body<JsonObject>().getValue("items").jsonArray
        assertEquals("deskguest", matches.single().jsonObject.getValue("username").jsonPrimitive.content)
        assertTrue(lookup("users", "%", "STAFF").body<JsonObject>().getValue("items").jsonArray.isEmpty())
        for (bad in listOf(lookup("users", "", "BAD"), lookup("reports", "", "ALL", -50),
            lookup("support", "", "ALL", 1), lookup("users", "x".repeat(121), "ALL"))) {
            assertTrue(bad.status.value in listOf(400,422))
        }
    }
}
