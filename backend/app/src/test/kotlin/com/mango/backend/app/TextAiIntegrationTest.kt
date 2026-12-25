package com.mango.backend.app

import com.mango.backend.common.*
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.UUID
import kotlin.test.*

class TextAiIntegrationTest : IntegrationTestBase() {
 @Test fun `text generation isolates chats reserves budget and never repeats requests`(): Unit = runBlocking {
  resetDatabase()
  val owner=UUID.randomUUID();val outsider=UUID.randomUUID();val chat=UUID.randomUUID();val message=UUID.randomUUID()
  database.transaction { c->
   c.update("DELETE FROM ai_text_settings")
   for((id,name) in listOf(owner to "aiowner",outsider to "aiother"))c.update("INSERT INTO users(id,email,password_hash,username,display_name) VALUES(?,?,?,?,?)",id,"$name@example.test","unused",name,name)
   c.update("INSERT INTO service_admins(user_id,role) VALUES(?,'ADMIN')",owner)
   c.update("INSERT INTO conversations(id,type,title,created_by) VALUES(?,'GROUP','AI test',?)",chat,owner)
   c.update("INSERT INTO conversation_members(conversation_id,user_id) VALUES(?,?)",chat,owner)
   c.update("INSERT INTO messages(id,conversation_id,sender_id,client_msg_id,seq,type,body) VALUES(?,?,?,'one',1,'TEXT','hello')",message,chat,owner)
  }
  val instructions=java.util.concurrent.CopyOnWriteArrayList<String>()
  var calls=0;var fail=false;var revoke=false
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/v1/chat/completions") { exchange->
   calls++
   assertEquals("Bearer fixture-app-key",exchange.requestHeaders.getFirst("Authorization"))
   assertEquals(owner.toString(),exchange.requestHeaders.getFirst("X-Mango-User"))
   assertNotNull(exchange.requestHeaders.getFirst("Idempotency-Key"))
   val payload=kotlinx.serialization.json.Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
   instructions.add(payload["messages"]!!.jsonArray.first().jsonObject["content"]!!.jsonPrimitive.content)
   if(revoke)runBlocking{database.transaction{it.update("UPDATE conversation_members SET left_at=now() WHERE conversation_id=?",chat)}}
   val bytes="""{"choices":[{"message":{"content":"Test answer"}}]}""".toByteArray()
   exchange.sendResponseHeaders(if(fail)503 else 200,bytes.size.toLong());exchange.responseBody.use{it.write(bytes)}
  }
  server.start()
  try {
   val store=TextAiStore(database,ByteArray(32){7},"http://127.0.0.1:${server.address.port}/v1")
   val admin=AdminService(database,config,time)
   fun settings(mode:String="gateway")=buildJsonObject{put("mode",mode);put("provider","openai");put("model","fixture");put("key","fixture-app-key");put("allow_users",true);put("monthly_microusd",500);put("request_microusd",100)}
   fun request(action:String="chat",id:UUID=UUID.randomUUID())=buildJsonObject{put("request_id",id.toString());put("action",action);put("prompt","hi");put("message_id",message.toString())}
   assertFalse(store.allowed(owner,admin,store.current()))
   assertFailsWith<AppException.Forbidden>{store.save(outsider,admin,settings())}
   store.save(owner,admin,settings())
   assertFalse(store.settings().containsKey("key"))
   assertFailsWith<AppException.Forbidden>{store.generate(outsider,admin,request("reply"))}
   assertEquals(0,calls)
   fun styled(action:String,tone:String) = JsonObject(request(action) + ("tone" to JsonPrimitive(tone)))
   assertFailsWith<AppException.BadRequest>{store.generate(owner,admin,styled("reply","other"))}
   assertFailsWith<AppException.BadRequest>{store.generate(owner,admin,styled("translate","creative"))}
   assertEquals(0,calls)
   val first=request("reply")
   assertEquals("Test answer",store.generate(owner,admin,first)["text"]!!.jsonPrimitive.content)
   assertFailsWith<AppException.Conflict>{store.generate(owner,admin,first)}
   assertEquals(1,calls)
   assertTrue(instructions.single().contains("polite"))
   store.generate(owner,admin,styled("reply","creative"))
   assertTrue(instructions.last().contains("creative"))
   fail=true;val failed=request()
   assertFailsWith<AppException.Unavailable>{store.generate(owner,admin,failed)}
   assertFailsWith<AppException.Conflict>{store.generate(owner,admin,failed)}
   assertEquals(3,calls)
   fail=false;revoke=true
   assertFailsWith<AppException.Forbidden>{store.generate(owner,admin,request("translate"))}
   assertEquals(4,calls)
   assertFailsWith<AppException.Forbidden>{store.generate(owner,admin,request("reply"))}
   assertEquals(4,calls)
   revoke=false;store.generate(owner,admin,request("summary"))
   assertTrue(instructions.last().contains("сводку"))
   assertFailsWith<AppException.Unavailable>{store.generate(owner,admin,request())}
   assertEquals(5,calls)
   store.save(owner,admin,settings("off"))
   assertFalse(store.allowed(owner,admin,store.current()))
   assertFailsWith<AppException.Forbidden>{store.generate(owner,admin,request())}
  } finally {server.stop(0)}
 }
}
