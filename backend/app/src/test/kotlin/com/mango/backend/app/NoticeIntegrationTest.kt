package com.mango.backend.app

import com.mango.backend.sync.EventBus
import com.mango.backend.sync.EventLog
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class NoticeIntegrationTest : IntegrationTestBase() {
    @BeforeEach fun clean() = resetDatabase()

    private fun worker() = NoticeBatches(database,AdminService(database,config,time),
        EventLog(time),EventBus.Noop,mail,time)

    @Test fun personalDeliveryIsAtomicAndScoped() = withApp { client ->
        val owner = client.newUser("notice-owner@example.test","noticeowner")
        val user = client.newUser("notice-user@example.test","noticeuser")
        assertTrue(bootstrapOwner(database,"noticeowner"))
        val id = client.get("/v1/users/me") { bearerAuth(user.accessToken) }.body<JsonObject>().getValue("id")
        mail.clear()
        val base = "/v1/admin/notifications"
        val inbox = "/v1/notifications"
        val requestId = UUID.randomUUID()
        val body = buildJsonObject {
            put("requestId",requestId.toString()); put("kind","team"); put("ids",JsonArray(listOf(id,id)))
            put("body","Welcome <script>"); put("everyone",false); put("email",true); put("expected",1)
        }
        suspend fun post(path: String, token: String, data: JsonObject) = client.post(path) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(data)
        }
        suspend fun feed() = client.get(inbox) { bearerAuth(user.accessToken) }.body<JsonObject>()
        assertEquals(HttpStatusCode.Unauthorized,client.get(inbox).status)
        assertEquals(HttpStatusCode.Forbidden,post(base,user.accessToken,body).status)
        assertEquals(HttpStatusCode.Forbidden,client.get(base){bearerAuth(user.accessToken)}.status)
        val settings = client.get("$inbox/settings"){bearerAuth(user.accessToken)}.body<JsonObject>()
        assertTrue(settings.getValue("team").jsonPrimitive.boolean)
        val key = client.get("$inbox/web-push") { bearerAuth(user.accessToken) }.body<JsonObject>()
        assertEquals(87,key.getValue("key").jsonPrimitive.content.length)
        val sub = buildJsonObject { put("enabled",true);put("endpoint","https://fcm.googleapis.com/fcm/send/fixture") }
        assertEquals(HttpStatusCode.OK,post("$inbox/web-push",user.accessToken,sub).status)
        val preview = post("$base/preview",owner.accessToken,body).body<JsonObject>()
        assertEquals(1,preview.getValue("total").jsonPrimitive.int)
        repeat(2) { assertEquals(HttpStatusCode.OK,post(base,owner.accessToken,body).status) }
        val different = JsonObject(body+("body" to JsonPrimitive("other")))
        assertEquals(HttpStatusCode.Conflict,post(base,owner.accessToken,different).status)
        val service = worker()
        assertEquals(1,service.step())
        assertEquals(0,worker().step())
        assertTrue(service.sendMail())
        assertFalse(service.sendMail())
        assertEquals("notice-user@example.test",mail.all().single().to)
        assertEquals("Welcome <script>",mail.all().single().body)
        var seen = false
        val web = NoticeWebPush(database) { req ->
            assertEquals(0L,req.bodyPublisher().get().contentLength())
            assertTrue(req.headers().firstValue("Authorization").get().startsWith("vapid t="))
            seen=true
            201
        }
        assertTrue(web.sendOne())
        assertTrue(seen)
        assertFalse(web.sendOne())
        val row = feed().getValue("items").jsonArray.single().jsonObject
        assertEquals("Welcome <script>",row.getValue("body").jsonPrimitive.content)
        assertTrue(row.getValue("official").jsonPrimitive.boolean)
        assertEquals(1,feed().getValue("unread").jsonPrimitive.int)
        val chat = row.getValue("conversationId").jsonPrimitive.content
        fun action(verb: String) = buildJsonObject {put("action",verb);put("id",row.getValue("id"))}
        assertEquals(0,post("$inbox/actions",owner.accessToken,action("remove")).body<JsonObject>().getValue("changed").jsonPrimitive.int)
        assertEquals(HttpStatusCode.OK,post("$inbox/actions",user.accessToken,action("read")).status)
        assertEquals(0,feed().getValue("unread").jsonPrimitive.int)
        assertEquals(HttpStatusCode.OK,post("$inbox/actions",user.accessToken,action("clearRead")).status)
        assertTrue(feed().getValue("items").jsonArray.isEmpty())
        val messages=client.get("/v1/conversations/$chat/messages"){bearerAuth(user.accessToken)}.body<JsonObject>()
        assertEquals(1,messages.getValue("items").jsonArray.size)
        val history=client.get(base){bearerAuth(owner.accessToken)}.body<JsonArray>().single().jsonObject
        assertEquals(1,history.getValue("mailed").jsonPrimitive.int)
        assertEquals(1,history.getValue("saved").jsonPrimitive.int)
        assertFalse("body" in history)
    }

    @Test fun roleRevocationStopsSnapshotAndMailIsRechecked() = withApp { client ->
        val owner=client.newUser("sender@example.test","sender")
        val user=client.newUser("recipient@example.test","recipient")
        assertTrue(bootstrapOwner(database,"sender"))
        val base="/v1/admin/notifications"
        val request=buildJsonObject {
            put("requestId",UUID.randomUUID().toString()); put("kind","service"); put("ids",JsonArray(emptyList()))
            put("body","Office hours"); put("everyone",true); put("email",true); put("expected",2);put("confirmAll",true)
        }
        suspend fun enqueue(data: JsonObject)=client.post(base){
            bearerAuth(owner.accessToken);contentType(ContentType.Application.Json);setBody(data)
        }
        assertTrue(enqueue(JsonObject(request+("confirmAll" to JsonPrimitive(false)))).status.value in listOf(400,422))
        assertEquals(HttpStatusCode.OK,enqueue(request).status)
        client.newUser("after@example.test","afterbatch")
        postgres.createConnection("").use { c ->
            c.createStatement().use { s ->
                s.executeUpdate("UPDATE users SET email_verified=false WHERE username='recipient'")
                s.executeUpdate("""INSERT INTO user_blocks(user_id,actor_id,reason)
                    SELECT id,id,'test' FROM users WHERE username='sender'""")
            }
        }
        val service = worker()
        assertEquals(0,service.step())
        assertFalse(service.sendMail())
        val result=client.get("/v1/notifications"){bearerAuth(user.accessToken)}.body<JsonObject>()
        assertTrue(result.getValue("items").jsonArray.isEmpty())
        postgres.createConnection("").use { c -> c.createStatement().use { s ->
            s.executeQuery("SELECT count(*) FROM notice_delivery WHERE state='skipped'").use {
                it.next()
                assertEquals(2,it.getInt(1))
            }
        } }
    }

    @Test fun snapshotHonoursDevicePreferencesAndDoesNotLeakToNewMembers() = withApp { client ->
        val admin = client.newUser("leader@example.test", "leader")
        val member = client.newUser("normal@example.test", "normal")
        assertTrue(bootstrapOwner(database,"leader"))
        val base = "/v1/notifications"
        val batch = "/v1/admin/notifications"
        suspend fun post(path: String, token: String, data: JsonObject) = client.post(path) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(data)
        }
        val binding = buildJsonObject {
            put("enabled",true)
            put("endpoint","https://fcm.googleapis.com/fcm/send/mango-fixture")
        }
        assertEquals(HttpStatusCode.OK, post("$base/web-push",member.accessToken,binding).status)
        val rotated = post("/v1/auth/refresh",member.accessToken,buildJsonObject {
            put("refreshToken",member.refreshToken)
        }).body<JsonObject>().getValue("accessToken").jsonPrimitive.content
        val push = client.get("$base/web-push") { bearerAuth(rotated) }.body<JsonObject>()
        assertTrue(push.getValue("enabled").jsonPrimitive.boolean)
        val prefs = buildJsonObject {
            put("service",false); put("team",true); put("chats",true); put("tasks",true)
            put("quiet",false); put("from",1380); put("to",390); put("zone","Asia/Yekaterinburg")
        }
        assertEquals(prefs, post("$base/settings",rotated,prefs).body<JsonObject>())
        val request = buildJsonObject {
            put("requestId",UUID.randomUUID().toString()); put("kind","service")
            put("ids",JsonArray(emptyList())); put("body","Test broadcast")
            put("everyone",true); put("email",true); put("expected",2); put("confirmAll",true)
        }
        assertEquals(HttpStatusCode.OK,post(batch,admin.accessToken,request).status)
        val later = client.newUser("new@example.test","newlistener")
        mail.clear()
        postgres.createConnection("").use { c -> c.createStatement().use {
            it.executeUpdate("UPDATE users SET email='different@example.test' WHERE username='normal'")
        } }
        val service = worker()
        assertEquals(2,service.step())
        repeat(3) { service.sendMail() }
        assertEquals("leader@example.test", mail.all().single().to)
        val web = NoticeWebPush(database) { error("Push disabled") }
        assertFalse(web.sendOne())
        suspend fun unread(token: String) = client.get("$base?unread=true") {
            bearerAuth(token)
        }.body<JsonObject>().getValue("unread").jsonPrimitive.int
        assertEquals(0,unread(later.accessToken))
        assertEquals(1,unread(rotated))
        assertEquals(1,unread(admin.accessToken))
        post("$base/actions",rotated,buildJsonObject { put("action","readAll") })
        assertEquals(0,unread(rotated))
        assertEquals(1,unread(admin.accessToken))
    }
}
