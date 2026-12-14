package com.mango.backend.app

import com.mango.backend.auth.CurrentUserResponse
import com.mango.backend.common.ApiJson
import com.mango.backend.common.UuidV7Generator
import com.mango.backend.sync.EventBus
import com.mango.backend.sync.EventLog
import com.mango.backend.tasks.TaskService
import com.mango.backend.tasks.TasksRepository
import com.mango.backend.tasks.automationTaskRoutes
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.UUID
import kotlin.test.*

class AutomationReplayIntegrationTest : IntegrationTestBase() {
    @BeforeEach fun clean() = resetDatabase()

    @ParameterizedTest
    @ValueSource(strings = ["", "   ", "  details  "])
    fun `retry preserves one task and one creation event`(description: String) {
        lateinit var owner: UUID
        withApp { client ->
            val user = client.newUser("forms@example.com", "formsuser")
            owner = client.get("/v1/users/me") { bearerAuth(user.accessToken) }
                .body<CurrentUserResponse>().id
        }
        val submission = UUID.randomUUID()
        val integrationKey = "synthetic-forms-key-for-local-tests-only"
        testApplication {
            application {
                install(ContentNegotiation) { json(ApiJson) }
                configureErrorHandling(config)
                val service = TaskService(database, TasksRepository(), EventLog(time),
                    EventBus.Noop, UuidV7Generator(), time)
                routing { automationTaskRoutes(service, database, integrationKey, owner.toString()) }
            }
            suspend fun submit(text: String, title: String = "  Meeting  ") = client.post("/v1/automation/tasks") {
                bearerAuth(integrationKey)
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject {
                    put("submissionId", submission.toString())
                    put("title", title)
                    put("description", text)
                }.toString())
            }
            val first = submit(description)
            assertEquals(HttpStatusCode.Created, first.status)
            val receipt = Json.parseToJsonElement(first.body<String>()).jsonObject
            val replay = submit(description)
            assertEquals(HttpStatusCode.OK, replay.status)
            assertEquals(receipt, Json.parseToJsonElement(replay.body<String>()).jsonObject)
            assertEquals(HttpStatusCode.OK, submit(description.trim(), "Meeting").status)
            assertEquals(HttpStatusCode.Conflict, submit("changed description").status)
            assertEquals(HttpStatusCode.Conflict, submit(description, "changed title").status)
            val taskId = UUID.fromString(receipt["taskId"]!!.jsonPrimitive.content)
            postgres.createConnection("").use { connection ->
                connection.prepareStatement("SELECT title,description FROM tasks WHERE id=?").use { statement ->
                    statement.setObject(1, taskId)
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals("Meeting", rows.getString("title"))
                        assertEquals(description.trim().takeIf { it.isNotEmpty() }, rows.getString("description"))
                        assertFalse(rows.next())
                    }
                }
                connection.prepareStatement("SELECT count(*) FROM task_events WHERE task_id=? AND event_type='CREATED'").use { statement ->
                    statement.setObject(1, taskId)
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals(1, rows.getInt(1))
                    }
                }
            }
        }
    }
}
