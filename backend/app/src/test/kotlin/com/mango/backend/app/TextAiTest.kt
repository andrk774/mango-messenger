package com.mango.backend.app
import com.mango.backend.common.AppException
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.Proxy
import java.net.InetSocketAddress
import java.util.UUID
import kotlin.test.*

class TextAiTest {
 @Test fun `direct AI requests never forward account or client request identifiers`(){
  val actor = UUID.randomUUID()
  val requestId = UUID.randomUUID()
  for ((provider, base, scheme) in listOf(
   Triple("openai", "https://api.openai.com/v1", "Bearer "),
   Triple("yandex", "https://ai.api.cloud.yandex.net/v1", "Api-Key "),
  )) {
   val request = textAiRequest("direct", provider, "http://mango-ai:8091/v1", "fixture", actor, requestId, "{}")
   assertEquals(URI("$base/chat/completions"), request.uri())
   assertEquals("POST", request.method())
   val headers = request.headers()
   assertEquals(setOf("Authorization", "Content-Type"), headers.map().keys)
   assertEquals(listOf(scheme + "fixture"), headers.allValues("Authorization"))
   assertEquals(listOf("application/json"), headers.allValues("Content-Type"))
  }
 }

 @Test fun `gateway retains identity and deduplication headers`(){
  val actor = UUID.randomUUID()
  val requestId = UUID.randomUUID()
  val request = textAiRequest("gateway", "yandex", "http://mango-ai:8091/v1/", "fixture", actor, requestId, "{}")
  assertEquals(URI("http://mango-ai:8091/v1/chat/completions"), request.uri())
  val headers = request.headers()
  assertEquals(listOf("Bearer fixture"), headers.allValues("Authorization"))
  assertEquals(listOf(actor.toString()), headers.allValues("X-Mango-User"))
  assertEquals(listOf(requestId.toString()), headers.allValues("Idempotency-Key"))
 }

 @Test fun `proxy is limited to direct OpenAI HTTPS and validates configuration`(){
  val selector=textAiProxySelector("ai-proxy.internal","3128")
  val proxy=selector.select(URI("https://api.openai.com/v1/chat/completions")).single()
  assertEquals(Proxy.Type.HTTP,proxy.type())
  assertEquals(3128,(proxy.address() as InetSocketAddress).port)
  for(url in listOf("http://api.openai.com/v1", "https://api.openai.com:444/v1", "https://api.openai.com.evil.test/v1", "https://ai.api.cloud.yandex.net/v1", "http://mango-ai:8091/v1")) {
   assertEquals(listOf(Proxy.NO_PROXY),selector.select(URI(url)))
  }
  assertEquals(listOf(Proxy.NO_PROXY),textAiProxySelector(null,null).select(URI("https://api.openai.com/v1")))
  for(port in listOf(null,"","zero","0","65536"))assertFailsWith<IllegalArgumentException>{textAiProxySelector("proxy",port)}
  assertFailsWith<IllegalArgumentException>{textAiProxySelector(null,"3128")}
 }
 @Test fun `history rejects tools system roles and unbounded context`(){
  assertTrue(validateAiHistory(JsonArray(emptyList())))
  assertTrue(validateAiHistory(Json.parseToJsonElement("""[{"role":"user","content":"hello"},{"role":"assistant","content":"hi"}]""").jsonArray))
  for(role in listOf("system","tool","assistant"))assertFalse(validateAiHistory(buildJsonArray{add(buildJsonObject{put("role",role);put("content","test")});add(buildJsonObject{put("role","assistant");put("content","test")})}))
  assertFalse(validateAiHistory(buildJsonArray{repeat(22){i->add(buildJsonObject{put("role",if(i%2==0)"user" else "assistant");put("content","a")})}}))
 }
 @Test fun `gateway requires operator configured endpoint`(){
  for(raw in listOf(null,"","file:///etc/passwd","https://key@host/v1","https://host/v1?secret=x"))assertFailsWith<AppException.BadRequest>{textAiEndpoint("gateway","openai",raw)}
  assertEquals("http://mango-ai:8091/v1",textAiEndpoint("gateway","openai","http://mango-ai:8091/v1/"))
  assertEquals("https://ai.api.cloud.yandex.net/v1",textAiEndpoint("direct","yandex",null))
 }
}
