package com.mango.backend.app

import com.mango.backend.common.*
import com.mango.backend.messaging.*
import com.mango.backend.sync.EventLog
import com.mango.backend.sync.EventBus
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class ScheduledIntegrationTest : IntegrationTestBase() {
    @Test fun scheduleAfterClosingClient() = withApp { client ->
        resetDatabase()
        val a=client.newUser("clock-a@example.test","clock_a").accessToken
        val b=client.newUser("clock-b@example.test","clock_b").accessToken
        val outsider=client.newUser("clock-c@example.test","clock_c").accessToken
        val uid=client.get("/v1/users/me"){bearerAuth(b)}.body<JsonObject>()["id"]!!.jsonPrimitive.content
        val chat=client.post("/v1/conversations"){
            bearerAuth(a);contentType(ContentType.Application.Json)
            setBody(CreateConversationRequest("GROUP",listOf(UUID.fromString(uid)),"Планы"))
        }.body<ConversationDto>().id
        val path="/v1/conversations/$chat/scheduled"
        val due=System.currentTimeMillis()+600000
        val id=UUID.randomUUID()
        suspend fun plan(token:String,op:UUID=id,ms:Long=due,body:String="Проверка")=client.post(path){
            bearerAuth(token);contentType(ContentType.Application.Json)
            setBody("""{"due":$ms,"message":{"clientMsgId":"$op","type":"TEXT","body":"$body"}}""")
        }.status
        suspend fun cancel(token:String,op:UUID)=client.delete("$path/$op"){bearerAuth(token)}.status
        suspend fun list(token:String)=client.get(path){bearerAuth(token)}.body<JsonObject>()["items"]!!.jsonArray
        assertEquals(HttpStatusCode.BadRequest,plan(a,ms=100))
        assertEquals(HttpStatusCode.Forbidden,plan(outsider))
        assertEquals(HttpStatusCode.OK,plan(a))
        assertEquals(HttpStatusCode.OK,plan(a))
        assertEquals(HttpStatusCode.Conflict,plan(a,body="Другое"))
        assertEquals(1,list(a).size)
        assertTrue(list(b).isEmpty())
        assertEquals(HttpStatusCode.Conflict,cancel(b,id))
        assertEquals(HttpStatusCode.OK,client.put("$path/$id"){
            bearerAuth(a);contentType(ContentType.Application.Json);setBody("""{"due":${due+10000}}""")
        }.status)
        assertEquals(due+10000,list(a).first().jsonObject["due"]!!.jsonPrimitive.long)
        val skipped=UUID.randomUUID()
        assertEquals(HttpStatusCode.OK,plan(a,skipped))
        assertEquals(HttpStatusCode.OK,cancel(a,skipped))
        val rejected=UUID.randomUUID()
        assertEquals(HttpStatusCode.OK,plan(b,rejected))
        val svc=MessageService(database,MessagingRepository(),EventLog(time),EventBus.Noop,UuidV7Generator(),time)
        suspend fun count()=database.readOnly{c->c.queryOne("SELECT count(*) FROM messages WHERE conversation_id=? AND type='TEXT'",chat){it.getInt(1)}}
        deliverScheduled(database,svc)
        assertEquals(0,count())
        database.transaction{c->
            c.update("UPDATE conversation_members SET left_at=now() WHERE conversation_id=? AND user_id=?",chat,UUID.fromString(uid))
            c.update("UPDATE scheduled_outbox SET due_at=now()-interval '1 minute'")
        }
        coroutineScope{awaitAll(async{deliverScheduled(database,svc)},async{deliverScheduled(database,svc)})}
        assertEquals(1,count())
        assertTrue(list(a).isEmpty())
        assertEquals(HttpStatusCode.Conflict,cancel(a,id))
        database.readOnly { c ->
            assertEquals("failed",c.queryOne("SELECT state FROM scheduled_outbox WHERE operation_id=?",rejected){it.getString(1)})
            assertEquals(0,c.queryOne("SELECT count(*) FROM scheduled_outbox WHERE state IN ('sent','cancelled') AND payload IS NOT NULL"){it.getInt(1)})
        }
    }

    @Test fun temporaryMessagesExpireAndAreRedacted() = withApp { client ->
        resetDatabase()
        val a = client.newUser("tmpa@example.test", "tmp_a").accessToken
        val b = client.newUser("tmpb@example.test", "tmp_b").accessToken
        val peer = client.get("/v1/users/me") { bearerAuth(b) }.body<JsonObject>()["id"]!!.jsonPrimitive.content
        val chat = client.post("/v1/conversations") {
            bearerAuth(a)
            contentType(ContentType.Application.Json)
            setBody(CreateConversationRequest("GROUP", listOf(UUID.fromString(peer)), "Test"))
        }.body<ConversationDto>().id
        val body = SendMessageRequest(UUID.randomUUID().toString(), body = "expiry-marker")
        suspend fun send(seconds: Int) = client.post("/v1/conversations/$chat/temporary?seconds=$seconds") {
            bearerAuth(a)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.BadRequest, send(1).status)
        val temp = send(60).body<MessageDto>()
        assertEquals(temp.createdAt.plusSeconds(60), temp.expiresAt)
        assertEquals(temp.id, send(60).body<MessageDto>().id)
        database.transaction { it.update("UPDATE messages SET expires_at=now()-interval '1 second' WHERE id=?", temp.id) }
        val service = MessageService(database, MessagingRepository(), EventLog(time), EventBus.Noop, UuidV7Generator(), time)
        service.expireDue()
        service.expireDue()
        database.readOnly { c ->
            assertNotNull(MessagingRepository().messageById(c,temp.id)?.deletedAt)
            assertEquals(0, c.queryOne("SELECT count(*) FROM sync_events WHERE payload::text LIKE '%expiry-marker%'") { it.getInt(1) })
        }
    }

    @Test fun pollVoteAndScheduledAttachment()=withApp {client->
        resetDatabase()
        val owner=client.newUser("qa-owner@example.test","owner_q").accessToken
        val member=client.newUser("qa-peer@example.test","peer_q").accessToken
        val other=client.newUser("qa-extra@example.test","other_q").accessToken
        suspend fun who(token:String)=UUID.fromString(client.get("/v1/users/me"){bearerAuth(token)}.body<JsonObject>()["id"]!!.jsonPrimitive.content)
        val peer=who(member)
        val author=who(owner)
        val chat=client.post("/v1/conversations"){
            bearerAuth(owner);contentType(ContentType.Application.Json)
            setBody(CreateConversationRequest("GROUP",listOf(peer),"Тест"))
        }.body<ConversationDto>().id
        val path="/v1/conversations/$chat"
        val poll=client.post("$path/polls"){
            bearerAuth(owner);contentType(ContentType.Application.Json);setBody("""{"question":"Где?","choices":["Офис","Кафе"]}""")
        }.body<JsonObject>()["id"]!!.jsonPrimitive.content
        suspend fun vote(t:String,option:Int)=client.put("$path/polls/$poll"){
            bearerAuth(t);contentType(ContentType.Application.Json);setBody("""{"choice":$option}""")
        }.status
        assertEquals(HttpStatusCode.OK,vote(member,0))
        assertEquals(HttpStatusCode.OK,vote(member,1))
        assertEquals(HttpStatusCode.Forbidden,vote(other,0))
        val row=client.get("$path/polls"){bearerAuth(member)}.body<JsonObject>()["items"]!!.jsonArray.single().jsonObject
        assertEquals("1",row["mine"].toString())
        assertEquals("""{"1":1}""",row["votes"].toString())
        val file=UUID.randomUUID()
        database.transaction{c->
            c.update("""INSERT INTO attachments(id,owner_id,conversation_id,storage_key,mime_type,size_bytes,file_name,scan_status,uploaded_at)
                VALUES(?,?,?,'fixture/test','text/plain',20,'test.txt','CLEAN',now())""",file,author,chat)
        }
        val id=UUID.randomUUID()
        val due=System.currentTimeMillis()+600000
        suspend fun plan(token:String)=client.post("$path/scheduled"){
            bearerAuth(token);contentType(ContentType.Application.Json)
            setBody("""{"due":$due,"message":{"clientMsgId":"$id","type":"FILE","attachmentIds":["$file"]}}""")
        }.status
        assertEquals(HttpStatusCode.BadRequest,plan(member))
        assertEquals(HttpStatusCode.OK,plan(owner))
        val svc=MessageService(database,MessagingRepository(),EventLog(time),EventBus.Noop,UuidV7Generator(),time)
        database.transaction{it.update("UPDATE scheduled_outbox SET due_at=now()-interval '1 minute'")}
        deliverScheduled(database,svc)
        database.readOnly{c->
            assertEquals("sent",c.queryOne("SELECT state FROM scheduled_outbox WHERE operation_id=?",id){it.getString(1)})
            assertTrue(c.queryOne("SELECT message_id IS NOT NULL FROM attachments WHERE id=?",file){it.getBoolean(1)}!!)
        }
    }
}
