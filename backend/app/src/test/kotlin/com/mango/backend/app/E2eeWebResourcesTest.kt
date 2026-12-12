package com.mango.backend.app

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Traverse actual browser imports: a compiled resource is useless if its route is missing. */
class E2eeWebResourcesTest : IntegrationTestBase() {
    @Test fun `ordinary deployment does not activate the E2EE user interface`() = withApp { client ->
        val response = client.get("/web/e2ee-entry.js")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(!response.bodyAsText().contains("window.mangoE2ee="))
    }

    @Test fun `staging deployment activates the E2EE user interface`() = withApp(e2eeStaging = true) { client ->
        assertTrue(client.get("/web/e2ee-entry.js").bodyAsText().contains("window.mangoE2ee="))
    }
    @Test fun `all relative E2EE module dependencies are served`() = withApp { client ->
        val pending = ArrayDeque(listOf("chat-client.mjs"))
        val visited = mutableSetOf<String>()
        val imports = Regex("(?:from\\s*|import\\s*\\()?[\"']\\./([a-zA-Z0-9_-]+\\.(?:mjs|js))[\"']")
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            if (!visited.add(name)) continue
            val response = client.get("/web/e2ee/$name")
            assertEquals(HttpStatusCode.OK, response.status, "Missing browser module: $name")
            assertTrue(response.headers["Content-Type"].orEmpty().contains("javascript"))
            imports.findAll(response.bodyAsText()).forEach { pending.addLast(it.groupValues[1]) }
        }
        assertTrue("legacy-history.mjs" in visited)
        assertTrue("recovery-payload.mjs" in visited)
        assertEquals(HttpStatusCode.OK, client.get("/web/e2ee/mango_e2ee_bg.wasm").status)
    }
}
