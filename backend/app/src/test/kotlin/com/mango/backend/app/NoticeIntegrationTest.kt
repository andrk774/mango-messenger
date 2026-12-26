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

    @Test fun equalSizeAudienceChangesRequireFreshConfirmationAndRetriesStayIdempotent() = withApp { client ->
        val owner = client.newUser("news@example.test","newsadmin")
        client.newUser("first@example.test","firsttarget")
        assertTrue(bootstrapOwner(database,"newsadmin"))
        val base = "/v1/admin/notifications"
        val data = buildJsonObject {
            put("everyone",true); put("ids",JsonArray(emptyList())); put("expected",2)
            put("confirmAll",true); put("kind","team"); put("email",false)
            put("body","Update"); put("requestId",UUID.randomUUID().toString())
        }
        suspend fun request(path:String, payload:JsonObject) = client.post(path) {
            bearerAuth(owner.accessToken); contentType(ContentType.Application.Json); setBody(payload)
        }
        suspend fun confirmed():JsonObject {
            val preview=request("$base/preview",data).body<JsonObject>()
            assertEquals(2,preview.getValue("total").jsonPrimitive.int)
            return JsonObject(data + ("audienceKey" to preview.getValue("audienceKey")))
        }
        val stale = confirmed()
        client.newUser("second@example.test","secondtarget")
        postgres.createConnection("").use { c -> c.createStatement().use { stmt ->
            stmt.executeUpdate("""INSERT INTO user_blocks(user_id,actor_id,reason)
                SELECT id,id,'fixture' FROM users WHERE username='firsttarget'""")
        } }
        assertEquals(HttpStatusCode.Conflict,request(base,stale).status)
        val current = confirmed()
        assertEquals(HttpStatusCode.OK,request(base,current).status)
        assertEquals(2,worker().step())
        // The same accepted operation can be retried even after a subsequent change in audience.
        assertEquals(HttpStatusCode.OK,request(base,stale).status)
        assertEquals(0,worker().step())
        val stats = client.get("/v1/notifications?countOnly=true") {
            bearerAuth(owner.accessToken)
        }.body<JsonObject>()
        assertEquals(setOf("unread"),stats.keys)
        assertEquals(1,stats.getValue("unread").jsonPrimitive.int)
    }

    @Test fun paginationRejectsExpiredCursorsAndPushSkipsDeletedMessages() = withApp { client ->
        val owner = client.newUser("publish@example.test","publisher")
        val user = client.newUser("inbox@example.test","inboxuser")
        assertTrue(bootstrapOwner(database,"publisher"))
        val uid = client.get("/v1/users/me"){ bearerAuth(user.accessToken) }.body<JsonObject>().getValue("id")
        val inbox = "/v1/notifications"
        suspend fun post(url:String,token:String,body:JsonObject) = client.post(url){
            bearerAuth(token); contentType(ContentType.Application.Json);setBody(body)
        }
        post("$inbox/web-push",user.accessToken,buildJsonObject {
            put("enabled",true);put("endpoint","https://fcm.googleapis.com/fcm/send/deleted")
        })
        val request = buildJsonObject {
            put("everyone",false);put("ids",JsonArray(listOf(uid)));put("expected",1)
            put("requestId",UUID.randomUUID().toString());put("kind","team");put("email",false);put("body","Only once")
        }
        assertEquals(HttpStatusCode.OK,post("/v1/admin/notifications",owner.accessToken,request).status)
        assertEquals(1,worker().step())
        val row=client.get(inbox){bearerAuth(user.accessToken)}.body<JsonObject>().getValue("items").jsonArray.single().jsonObject
        val id=row.getValue("id").jsonPrimitive.content
        postgres.createConnection("").use { c ->
            c.prepareStatement("UPDATE messages SET deleted_at=now() WHERE id=?").use {
                it.setObject(1,UUID.fromString(row.getValue("messageId").jsonPrimitive.content))
                it.executeUpdate()
            }
        }
        var signalled=false
        NoticeWebPush(database) { signalled=true;201 }.sendOne()
        assertFalse(signalled)
        post("$inbox/actions",user.accessToken,buildJsonObject { put("action","remove"); put("id",id) })
        assertEquals(HttpStatusCode.Conflict,client.get("$inbox?before=$id"){bearerAuth(user.accessToken)}.status)
    }

    @Test fun inactiveDirectChatDoesNotBlockOtherRecipientsOrLaterBatches() = withApp { client ->
        val owner = client.newUser("dispatch@example.test","dispatch")
        val inactive = client.newUser("archive@example.test","archived")
        val other = client.newUser("current@example.test","currentuser")
        assertTrue(bootstrapOwner(database,"dispatch"))
        val base = "/v1/admin/notifications"
        suspend fun submit() {
            val result = client.post(base) {
                bearerAuth(owner.accessToken)
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject {
                    put("requestId",UUID.randomUUID().toString()); put("kind","service")
                    put("ids",JsonArray(emptyList())); put("body","Announcement")
                    put("everyone",true); put("email",false); put("expected",3); put("confirmAll",true)
                })
            }
            assertEquals(HttpStatusCode.OK,result.status)
        }
        submit()
        assertEquals(3,worker().step())
        postgres.createConnection("").use { c -> c.createStatement().use { stmt ->
            assertEquals(1,stmt.executeUpdate("""UPDATE conversation_members SET left_at=now()
                WHERE user_id=(SELECT id FROM users WHERE username='archived')"""))
        } }
        repeat(2) { submit(); assertEquals(2,worker().step()) }
        val history = client.get(base) { bearerAuth(owner.accessToken) }.body<JsonArray>()
        assertEquals(listOf(1,1,0), history.map { it.jsonObject.getValue("skipped").jsonPrimitive.int })
        suspend fun count(token: String) = client.get("/v1/notifications?countOnly=true") {
            bearerAuth(token)
        }.body<JsonObject>().getValue("unread").jsonPrimitive.int
        assertEquals(3,count(other.accessToken))
        assertEquals(0,count(inactive.accessToken))
    }
}
