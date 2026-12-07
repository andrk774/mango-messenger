package com.mango.backend.app

import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.runTestApplication
import com.mango.backend.common.ApiJson
import com.mango.backend.common.NoopRateLimiter
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class CloudboxIntegrationTest: IntegrationTestBase() {
    // A loopback SSH test database can have WAN latency; Ktor's default
    // testApplication wrapper hard-codes a one-minute timeout including startup.
    private fun withBridgeApp(block:suspend (HttpClient)->Unit)=runBlocking {
        withTimeout(600_000) {
            runTestApplication {
                application {mangoModule(config=config,database=database,time=time,mailSender=mail,rateLimiter=NoopRateLimiter)}
                val client=createClient {install(ContentNegotiation){json(ApiJson)};expectSuccess=false}
                block(client)
            }
        }
    }
    @BeforeEach fun clean()=resetDatabase()
    @org.junit.jupiter.api.Timeout(value=10,unit=java.util.concurrent.TimeUnit.MINUTES)
    @Test fun `delegation requires PKCE is scoped isolated and revocable`()=withBridgeApp {client ->
        val callback=System.getenv("CLOUDBOX_REDIRECT_URI") ?: error("test callback required")
        val alice=client.newUser("bridge-a@example.com","bridgealice")
        val bob=client.newUser("bridge-b@example.com","bridgebob")
        val contactId=UUID.randomUUID().toString()
        client.put("/v1/users/me/contacts") {bearerAuth(alice.accessToken);contentType(ContentType.Application.Json);setBody(CloudContactInput(contactId,"Alice friend","+10000000001"))}
        client.put("/v1/users/me/contacts") {bearerAuth(bob.accessToken);contentType(ContentType.Application.Json);setBody(CloudContactInput(contactId,"Bob private friend","+10000000002"))}
        val verifier="v".repeat(43)
        fun request(scope:String,redirect:String=callback)=buildJsonObject {
            put("client_id","cloudbox");put("response_type","code");put("redirect_uri",redirect);put("scope",scope);put("state","s".repeat(43));put("code_challenge_method","S256");put("code_challenge",cloudboxHash(verifier))
        }
        suspend fun issue(scope:String):String {
            val res=client.post("/v1/cloudbox/authorize") {bearerAuth(alice.accessToken);contentType(ContentType.Application.Json);setBody(request(scope))}
            assertEquals(HttpStatusCode.OK,res.status)
            return Url(res.body<JsonObject>()["redirect_uri"]!!.jsonPrimitive.content).parameters["code"]!!
        }
        suspend fun exchange(code:String,proof:String=verifier)=client.post("/v1/cloudbox/token") {setBody(FormDataContent(Parameters.build {
            append("client_id","cloudbox");append("grant_type","authorization_code");append("redirect_uri",callback);append("code",code);append("code_verifier",proof)
        }))}
        assertEquals(HttpStatusCode.Unauthorized,client.post("/v1/cloudbox/authorize") {contentType(ContentType.Application.Json);setBody(request("contacts"))}.status)
        assertEquals(HttpStatusCode.BadRequest,client.post("/v1/cloudbox/authorize") {bearerAuth(alice.accessToken);contentType(ContentType.Application.Json);setBody(request("contacts","https://evil.example/callback"))}.status)
        assertEquals(HttpStatusCode.BadRequest,client.post("/v1/cloudbox/authorize") {bearerAuth(alice.accessToken);contentType(ContentType.Application.Json);setBody(request("contacts admin"))}.status)
        val code=issue("contacts")
        assertEquals(HttpStatusCode.Unauthorized,exchange(code,"w".repeat(43)).status)
        val response=exchange(code);assertEquals(HttpStatusCode.OK,response.status)
        val grant=response.body<JsonObject>()["access_token"]!!.jsonPrimitive.content
        assertEquals(HttpStatusCode.Unauthorized,exchange(code).status)
        val contacts=client.get("/v1/cloudbox/contacts") {bearerAuth(grant)}.body<JsonArray>()
        assertEquals(1,contacts.size);assertEquals("Alice friend",contacts[0].jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(HttpStatusCode.Forbidden,client.get("/v1/cloudbox/conversations") {bearerAuth(grant)}.status)
        assertEquals(HttpStatusCode.Unauthorized,client.get("/v1/users/me/contacts") {bearerAuth(grant)}.status)
        assertEquals(HttpStatusCode.NoContent,client.delete("/v1/cloudbox/grants") {bearerAuth(bob.accessToken)}.status)
        assertEquals(HttpStatusCode.OK,client.get("/v1/cloudbox/contacts") {bearerAuth(grant)}.status)
        assertEquals(HttpStatusCode.NoContent,client.delete("/v1/cloudbox/connection") {bearerAuth(grant)}.status)
        assertEquals(HttpStatusCode.Unauthorized,client.get("/v1/cloudbox/contacts") {bearerAuth(grant)}.status)
        val second=exchange(issue("contacts messages")).body<JsonObject>()["access_token"]!!.jsonPrimitive.content
        assertEquals(HttpStatusCode.OK,client.get("/v1/cloudbox/conversations") {bearerAuth(second)}.status)
        assertEquals(HttpStatusCode.Forbidden,client.get("/v1/cloudbox/conversations/${UUID.randomUUID()}/messages") {bearerAuth(second)}.status)
        // Account blocking revokes even idle delegated credentials.
        postgres.createConnection("").use {c -> c.createStatement().executeUpdate("UPDATE sessions SET revoked_at=now(),revoked_reason='LOGOUT' WHERE user_id=(SELECT id FROM users WHERE username='bridgealice')")}
        assertEquals(HttpStatusCode.Unauthorized,client.get("/v1/cloudbox/contacts") {bearerAuth(second)}.status)
    }
    @Test fun `redirect is exact HTTPS callback only`() {
        assertNotNull(cloudboxRedirect("https://cloudbox.example/api/connections/messenger/callback"))
        for(u in listOf("http://cloudbox.example/api/connections/messenger/callback","https://user@cloudbox.example/api/connections/messenger/callback","https://cloudbox.example/evil","https://cloudbox.example/api/connections/messenger/callback?next=evil"))assertNull(cloudboxRedirect(u))
    }
}
