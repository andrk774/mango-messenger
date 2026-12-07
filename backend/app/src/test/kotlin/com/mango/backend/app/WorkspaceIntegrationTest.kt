package com.mango.backend.app

import com.mango.backend.tasks.CreateTaskRequest
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class WorkspaceIntegrationTest:IntegrationTestBase(){
 @Test fun `limits and CloudBox links are enforced on server`()=withApp{client->
  resetDatabase()
  val a=client.newUser("workspace@example.test","workspace")
  val outsider=client.newUser("outsiderws@example.test","outsiderws")
  val board=UUID.randomUUID();val first=UUID.randomUUID();val second=UUID.randomUUID()
  suspend fun command(body:JsonObject,token:String=a.accessToken)=client.post("/v1/boards/$board"){bearerAuth(token);contentType(ContentType.Application.Json);setBody(body)}
  client.post("/v1/boards"){bearerAuth(a.accessToken);contentType(ContentType.Application.Json);setBody(buildJsonObject{put("id",board.toString());put("title","Workspace")})}
  for(id in listOf(first,second))client.post("/v1/tasks"){bearerAuth(a.accessToken);contentType(ContentType.Application.Json);setBody(CreateTaskRequest(id,"Task"))}
  val columns=buildJsonArray{add(buildJsonObject{put("id","doing");put("title","В работе");put("wipLimit",1)})}
  assertEquals(HttpStatusCode.OK,command(buildJsonObject{put("op","settings");put("version",1);put("title","Workspace");put("columns",columns)}).status)
  fun place(task:UUID,version:Long)=buildJsonObject{put("op","place");put("version",version);put("taskId",task.toString());put("columnId","doing")}
  assertEquals(HttpStatusCode.OK,command(place(first,2)).status)
  assertEquals(HttpStatusCode.Conflict,command(place(second,3)).status)
  assertEquals(HttpStatusCode.OK,command(place(first,3)).status) // Reordering at capacity is allowed.
  fun attach(url:String,task:UUID=first)=buildJsonObject{put("op","attach");put("version",4);put("taskId",task.toString());put("assetId",UUID.randomUUID().toString());put("title","Plan.pdf");put("url",url)}
  val url="https://cloud.mangoecosystem.ru/s/abcdefgh12345678"
  assertEquals(HttpStatusCode.Forbidden,command(attach(url),outsider.accessToken).status)
  assertEquals(HttpStatusCode.Forbidden,command(attach(url,second)).status)
  for(bad in listOf("https://evil.test/s/abcdefgh","javascript:alert(1)","https://cloud.mangoecosystem.ru@evil.test/s/abcdefgh","https://cloud.mangoecosystem.ru/s/abcdefgh?token=secret"))assertEquals(HttpStatusCode.BadRequest,command(attach(bad)).status)
  assertEquals(HttpStatusCode.OK,command(attach(url)).status)
  val snapshot:JsonObject=client.get("/v1/boards/$board"){bearerAuth(a.accessToken)}.body()
  val asset=snapshot["assets"]!!.jsonArray.single().jsonObject
  assertEquals(url,asset["url"]!!.jsonPrimitive.content)
  assertEquals(HttpStatusCode.OK,command(buildJsonObject{put("op","detach");put("version",5);put("taskId",first.toString());put("assetId",asset["id"]!!)}).status)
  val after:JsonObject=client.get("/v1/boards/$board"){bearerAuth(a.accessToken)}.body()
  assertTrue(after["assets"]!!.jsonArray.isEmpty())
 }
}
