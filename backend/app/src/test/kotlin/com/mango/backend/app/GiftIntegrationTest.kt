package com.mango.backend.app

import com.mango.backend.common.*
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class GiftIntegrationTest:IntegrationTestBase() {
 @BeforeEach fun clean(){
  resetDatabase()
  // The shared reset truncates every application table, including migration seed data.
  val migration=javaClass.getResource("/db/migration/V026__gifts.sql")!!.readText()
  postgres.createConnection("").use {c->c.createStatement().use {it.execute("INSERT INTO gift_designs"+migration.substringAfter("INSERT INTO gift_designs"))}}
 }
 private val star="00000000-0000-4000-8000-000000000003"
 private val mango="00000000-0000-4000-8000-000000000001"
 private fun uid(username:String)=postgres.createConnection("").use {c->c.queryOne("SELECT id FROM users WHERE username=?",username){it.uuid("id")}!!}
 private fun balance(username:String,amount:Long){postgres.createConnection("").use {c->c.update("INSERT INTO account_balances(user_id,points) VALUES (?,?) ON CONFLICT(user_id) DO UPDATE SET points=excluded.points",uid(username),amount)}}
 private fun points(username:String)=postgres.createConnection("").use {c->c.queryOne("SELECT points FROM account_balances WHERE user_id=?",uid(username)){it.getLong(1)}?:0L}
 private fun action(kind:String,gift:String?=null,price:Long=0)=GiftAction(UUID.randomUUID().toString(),kind,giftId=gift,price=price)
 @Test fun `send retries are atomic and private by default`()=withApp {client->
  val a=client.newUser("g1@example.com","giftsender");val b=client.newUser("g2@example.com","giftreceiver");balance("giftsender",100)
  val request=GiftAction(UUID.randomUUID().toString(),"SEND",designId=mango,recipient="@giftreceiver",price=10,note="Private greeting",anonymous=true)
  suspend fun send(body:GiftAction)=client.post("/v1/gifts/actions"){bearerAuth(a.accessToken);contentType(ContentType.Application.Json);setBody(body)}
  val responses=coroutineScope {(1..6).map{async{send(request)}}.awaitAll()}
  responses.forEach{assertEquals(HttpStatusCode.OK,it.status)};assertEquals(1,responses.map{it.body<JsonObject>()}.distinct().size);assertEquals(90,points("giftsender"))
  assertEquals(HttpStatusCode.Conflict,send(request.copy(note="different")).status)
  val service=GiftService(database);val owned=service.list(uid("giftreceiver"),null,false,0);assertEquals(1,owned.size);assertEquals("Private greeting",owned[0].jsonObject["note"]!!.jsonPrimitive.content)
  assertTrue(service.list(uid("giftsender"),uid("giftreceiver"),false,0).isEmpty())
  val id=owned[0].jsonObject["id"]!!.jsonPrimitive.content
  assertFailsWith<AppException.Forbidden>{service.act(uid("giftsender"),action("DISPLAY",id).copy(displayed=true))}
  service.act(uid("giftreceiver"),action("DISPLAY",id).copy(displayed=true))
  val public=service.list(uid("giftsender"),uid("giftreceiver"),false,0).single().jsonObject;assertFalse(public.containsKey("note"));assertFalse(public.containsKey("senderId"))
  assertEquals(HttpStatusCode.Unauthorized,client.get("/v1/gifts/catalog").status)
  assertEquals(HttpStatusCode.OK,client.get("/v1/gifts/catalog"){bearerAuth(b.accessToken)}.status)
 }
 @Test fun `two buyers cannot buy the same listing and retry does not charge twice`()=withApp {client->
  for(n in listOf("seller","buyera","buyerb")) {client.newUser("$n@example.com",n);balance(n,1000)}
  val s=GiftService(database);val seller=uid("seller");val id=s.act(seller,action("SEND",price=100).copy(designId=star,recipient="seller"))["giftId"]!!.jsonPrimitive.content
  s.act(seller,action("LIST",id,200));val listing=s.list(seller,null,true,0).single().jsonObject["listingId"]!!.jsonPrimitive.content
  val buyers=listOf(uid("buyera"),uid("buyerb"));val requests=buyers.map{action("BUY",id,200).copy(listingId=listing)}
  val results=coroutineScope{buyers.mapIndexed{i,u->async{runCatching{s.act(u,requests[i])}}}.awaitAll()}
  assertEquals(1,results.count{it.isSuccess});assertTrue(results.first{it.isFailure}.exceptionOrNull() is AppException.Conflict)
  val winner=results.indexOfFirst{it.isSuccess};s.act(buyers[winner],requests[winner]);assertEquals(1100,points("seller"));assertEquals(1800,points("buyera")+points("buyerb"));assertTrue(s.list(seller,null,true,0).isEmpty())
  assertEquals(1,s.list(buyers[winner],null,false,0).size)
 }
 @Test fun `insufficient points and seller overflow roll back ownership and both balances`()=withApp {client->
  for(n in listOf("owner","poor"))client.newUser("$n@example.com",n)
  val s=GiftService(database);val owner=uid("owner");val poor=uid("poor")
  assertFailsWith<AppException.BadRequest>{s.act(poor,action("SEND",price=100).copy(designId=star,recipient="owner"))};assertTrue(s.list(owner,null,false,0).isEmpty())
  balance("owner",100);balance("poor",500)
  val id=s.act(owner,action("SEND",price=100).copy(designId=star,recipient="owner"))["giftId"]!!.jsonPrimitive.content
  s.act(owner,action("LIST",id,200));val l=s.list(owner,null,true,0).single().jsonObject["listingId"]!!.jsonPrimitive.content
  balance("owner",1_000_000_000_000L)
  assertFailsWith<AppException.Conflict>{s.act(poor,action("BUY",id,200).copy(listingId=l))}
  assertEquals(500,points("poor"));assertEquals(1_000_000_000_000L,points("owner"));assertEquals(1,s.list(owner,null,false,0).size);assertEquals(1,s.list(owner,null,true,0).size)
 }
 @Test fun `edition supply and stale listing are enforced`()=withApp {client->
  for(n in listOf("limitone","limittwo")){client.newUser("$n@example.com",n);balance(n,500)}
  postgres.createConnection("").use{it.update("UPDATE gift_designs SET supply=1 WHERE id=?",UUID.fromString(star))}
  val s=GiftService(database);val users=listOf("limitone","limittwo")
  val result=coroutineScope{users.map{n->async{runCatching{s.act(uid(n),action("SEND",price=100).copy(designId=star,recipient=n))}}}.awaitAll()}
  assertEquals(1,result.count{it.isSuccess});assertEquals(900,points("limitone")+points("limittwo"))
  val i=result.indexOfFirst{it.isSuccess};val owner=uid(users[i]);val buyer=uid(users[1-i]);val id=result[i].getOrThrow()["giftId"]!!.jsonPrimitive.content
  s.act(owner,action("LIST",id,150));val old=s.list(owner,null,true,0).single().jsonObject["listingId"]!!.jsonPrimitive.content
  s.act(owner,action("UNLIST",id));s.act(owner,action("LIST",id,150))
  assertFailsWith<AppException.Conflict>{s.act(buyer,action("BUY",id,150).copy(listingId=old))}
 }
 @Test fun `only collectibles transfer and private greetings do not transfer`()=withApp{client->
  for(n in listOf("source","target","third")){client.newUser("$n@example.com",n);balance(n,300)}
  val s=GiftService(database);val source=uid("source");val target=uid("target");val third=uid("third")
  val normal=s.act(source,action("SEND",price=10).copy(designId=mango,recipient="target"))["giftId"]!!.jsonPrimitive.content
  assertFailsWith<AppException.BadRequest>{s.act(target,action("LIST",normal,10))}
  assertFailsWith<AppException.BadRequest>{s.act(target,action("TRANSFER",normal).copy(recipient="third"))}
  val id=s.act(source,action("SEND",price=100).copy(designId=star,recipient="target",note="secret"))["giftId"]!!.jsonPrimitive.content
  s.act(target,action("LIST",id,200));assertFailsWith<AppException.Conflict>{s.act(target,action("TRANSFER",id).copy(recipient="third"))};s.act(target,action("UNLIST",id))
  s.act(target,action("TRANSFER",id).copy(recipient="third"));assertFalse(s.list(third,null,false,0).single().jsonObject.containsKey("note"));assertEquals(2,s.history(third,UUID.fromString(id)).size)
  assertFailsWith<AppException.Forbidden>{s.history(source,UUID.fromString(id))}
 }
 @Test fun `AI draft is persisted reused private and can mint only once`()=withApp{client->
  for(n in listOf("artist","viewer")){client.newUser("$n@example.com",n);balance(n,300)}
  var calls=0;val png=java.io.ByteArrayOutputStream().use{out->javax.imageio.ImageIO.write(java.awt.image.BufferedImage(8,8,2),"png",out);java.util.Base64.getEncoder().encodeToString(out.toByteArray())}
  val s=GiftService(database){_,_->calls++;buildJsonObject{put("image",png)}};val artist=uid("artist");val viewer=uid("viewer");val draft=GiftDraft(UUID.randomUUID().toString(),"Crystal cat","A small crystal cat")
  s.generate(artist,draft);s.generate(artist,draft);assertEquals(1,calls);assertEquals(300,points("artist"));assertTrue(s.image(artist,UUID.fromString(draft.id)).isNotEmpty())
  assertFailsWith<AppException.NotFound>{s.image(viewer,UUID.fromString(draft.id))};assertEquals(4,s.catalog(viewer).size)
  s.act(artist,action("SEND",price=100).copy(designId=draft.id,recipient="viewer"));assertTrue(s.image(viewer,UUID.fromString(draft.id)).isNotEmpty())
  assertFailsWith<AppException.Conflict>{s.act(artist,action("SEND",price=100).copy(designId=draft.id,recipient="viewer"))};assertEquals(200,points("artist"))
 }
 @Test fun `AI failure does not charge points or silently retry provider`()=withApp{client->
  client.newUser("failed@example.com","failed");balance("failed",200);var calls=0;val s=GiftService(database){_,_->calls++;throw AppException.Unavailable("Provider unavailable")};val draft=GiftDraft(UUID.randomUUID().toString(),"Test","Test gift")
  assertFailsWith<AppException.Unavailable>{s.generate(uid("failed"),draft)};assertFailsWith<AppException.Conflict>{s.generate(uid("failed"),draft)};assertEquals(1,calls);assertEquals(200,points("failed"))
 }

    @Test fun singleGiftUsesIntegerValuesAndPreservesOldRetries() = withApp { client ->
        val user = client.newUser("unit@example.com", "unitbuyer")
        balance("unitbuyer", 500)
        val request = action("SEND", price=100).copy(designId=star, recipient="unitbuyer")
        val body = ApiJson.encodeToJsonElement(request).jsonObject
        suspend fun submit(value: JsonObject) = client.post("/v1/gifts/actions") {
            bearerAuth(user.accessToken)
            contentType(ContentType.Application.Json)
            setBody(value)
        }
        for (quantity in listOf(JsonPrimitive(-1), JsonPrimitive(0), JsonPrimitive(2),
                JsonPrimitive(99999), JsonPrimitive("1"), JsonPrimitive(1.5), JsonNull)) {
            assertEquals(HttpStatusCode.BadRequest, submit(JsonObject(body + ("quantity" to quantity))).status)
        }
        for (price in listOf(JsonPrimitive("100"), JsonPrimitive(100.2), JsonNull)) {
            assertEquals(HttpStatusCode.BadRequest, submit(JsonObject(body + ("price" to price))).status)
        }
        assertEquals(500L, points("unitbuyer"))
        assertTrue(GiftService(database).list(uid("unitbuyer"), null, false, 0).isEmpty())
        val legacy = submit(body)
        assertEquals(HttpStatusCode.OK, legacy.status)
        val retry = submit(JsonObject(body + ("quantity" to JsonPrimitive(1))))
        assertEquals(HttpStatusCode.OK, retry.status)
        assertEquals(legacy.body<JsonObject>(), retry.body<JsonObject>())
        assertEquals(400L, points("unitbuyer"))
        assertEquals(1, GiftService(database).list(uid("unitbuyer"), null, false, 0).size)
    }

    @Test fun catalogRevisionPreservesBalanceAndInventory() = withApp { client ->
        client.newUser("keeper@example.com", "keeper")
        val owner = uid("keeper")
        balance("keeper", 500)
        val service = GiftService(database)
        val selection = action("SEND", price=110).copy(designId=star, recipient="keeper")
        assertFailsWith<AppException.Conflict> { service.act(owner, selection) }
        assertEquals(500L, points("keeper"))
        assertTrue(service.list(owner, null, false, 0).isEmpty())
        service.act(owner, selection.copy(price=100))
        assertEquals(400L, points("keeper"))
        assertEquals(1, service.list(owner, null, false, 0).size)
    }

    @Test fun listingRangeAndOfferConfirmationAreEnforced() = withApp { client ->
        for (name in listOf("seller","visitor")) {
            client.newUser("$name@example.com", name)
            balance(name, 500)
        }
        val seller = uid("seller")
        val visitor = uid("visitor")
        val service = GiftService(database)
        val gift = service.act(seller, action("SEND",price=100).copy(designId=star,recipient="seller"))["giftId"]!!.jsonPrimitive.content
        for (amount in listOf(-1L, 0L, 1_000_001L)) {
            assertFailsWith<AppException.BadRequest> { service.act(seller, action("LIST", gift, amount)) }
            assertTrue(service.list(seller, null, true, 0).isEmpty())
        }
        for (amount in listOf(1L, 1_000_000L)) {
            service.act(seller, action("LIST", gift, amount))
            service.act(seller, action("UNLIST", gift))
        }
        service.act(seller, action("LIST", gift, 200L))
        val listing = service.list(seller,null,true,0).single().jsonObject["listingId"]!!.jsonPrimitive.content
        val confirmation = action("BUY",gift,180L).copy(listingId=listing)
        assertFailsWith<AppException.Conflict> { service.act(visitor, confirmation) }
        assertEquals(400L, points("seller"))
        assertEquals(500L, points("visitor"))
        assertEquals(1, service.list(seller, null, false, 0).size)
        assertTrue(service.list(visitor, null, false, 0).isEmpty())
        service.act(visitor, confirmation.copy(price=200L))
        assertEquals(600L, points("seller"))
        assertEquals(300L, points("visitor"))
    }
}
