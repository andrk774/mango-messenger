package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.*
import io.ktor.http.ContentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.sql.Connection
import java.sql.ResultSet
import java.util.UUID
import java.util.Base64
import javax.imageio.ImageIO

@Serializable data class GiftAction(
 val id:String, val action:String, val designId:String?=null, val giftId:String?=null,
 val recipient:String?=null, val price:Long=0, val listingId:String?=null,
 val note:String="", val anonymous:Boolean=false, val displayed:Boolean=false,
)
@Serializable data class GiftDraft(val id:String,val name:String,val prompt:String)
/** A gift action addresses one instance. Keep the canonical GiftAction unchanged:
 * old clients omit quantity, and retries compare stored serialized requests. */
private fun JsonObject.giftAction(): GiftAction {
    if (containsKey("quantity") && get("quantity") != JsonPrimitive(1)) {
        throw AppException.BadRequest("За одну операцию можно выбрать только один подарок")
    }
    val price = get("price")
    if (price != null && (price !is JsonPrimitive || price.isString || price.content.toLongOrNull() == null)) {
        throw AppException.BadRequest("Укажите цену целым числом баллов")
    }
    return try {
        ApiJson.decodeFromJsonElement<GiftAction>(this)
    } catch (_: kotlinx.serialization.SerializationException) {
        throw AppException.BadRequest("Проверьте данные операции с подарком")
    }
}

private fun giftId(value:String?)=value?.toUuidOrNull()?:throw AppException.BadRequest("Некорректный идентификатор подарка")
private fun giftUser(c:Connection,id:UUID) {
 if(c.queryOne("SELECT email_verified FROM users WHERE id=? AND deleted_at IS NULL",id){it.getBoolean(1)}!=true || c.isBlocked(id))
  throw AppException.Forbidden("Подтвердите email и проверьте доступ к аккаунту")
}
private fun giftDesign(r:ResultSet)=buildJsonObject {
 put("id",r.getString("id"));put("name",r.getString("name"));put("art",r.getString("art"));put("price",r.getLong("price"));put("collectible",r.getBoolean("collectible"))
 put("supply",r.intOrNull("supply")?.let(::JsonPrimitive)?:JsonNull);put("minted",r.getInt("minted"))
}

/** Small bounded transactions, one economic lock across all server instances.
 * The lock deliberately favours correctness over marketplace throughput; no network I/O inside it.
 */
class GiftService(private val db:Database,private val generator:suspend(UUID,JsonObject)->JsonObject={u,b->ImageGenerationStore(db).generate(u,b,forGift=true)}) {
 suspend fun catalog(actor:UUID)=db.readOnly {c->giftUser(c,actor);JsonArray(c.query("SELECT * FROM gift_designs WHERE enabled AND (creator_id IS NULL OR creator_id=?) ORDER BY created_at DESC,id LIMIT 200",actor,map=::giftDesign))}
 suspend fun list(actor:UUID,owner:UUID?,market:Boolean,offset:Int)=db.readOnly {c->
  giftUser(c,actor)
  val target=owner?:actor
  val filter=if(market) "l.id IS NOT NULL" else "g.owner_id=? AND (g.owner_id=? OR g.displayed)"
  val args=if(market) arrayOf<Any>(offset) else arrayOf<Any>(target,actor,offset)
  JsonArray(c.query("""SELECT g.*,d.name,d.art,d.collectible,l.id listing_id,l.price listing_price,u.display_name owner_name,s.display_name sender_name
   FROM gifts g JOIN gift_designs d ON d.id=g.design_id JOIN users u ON u.id=g.owner_id
   JOIN users s ON s.id=g.sender_id LEFT JOIN gift_listings l ON l.gift_id=g.id WHERE $filter ORDER BY g.created_at DESC,g.id LIMIT 50 OFFSET ?""",*args){r->buildJsonObject {
    put("id",r.getString("id"));put("designId",r.getString("design_id"));put("name",r.getString("name"));put("art",r.getString("art"));put("serial",r.getInt("serial"));put("collectible",r.getBoolean("collectible"));put("ownerId",r.getString("owner_id"));put("ownerName",r.getString("owner_name"));put("displayed",r.getBoolean("displayed"));put("mine",r.uuid("owner_id")==actor)
    put("listingId",r.getString("listing_id")?.let(::JsonPrimitive)?:JsonNull);put("price",r.longOrNull("listing_price")?.let(::JsonPrimitive)?:JsonNull)
    // Greetings stay private; an anonymous sender is visible only to the original recipient.
    if(r.uuid("owner_id")==r.uuid("recipient_id")) {
     if(r.uuid("owner_id")==actor) {put("note",r.getString("note"));put("anonymous",r.getBoolean("anonymous"))}
     if(r.uuid("owner_id")==actor || !r.getBoolean("anonymous")) {put("senderId",r.getString("sender_id"));put("senderName",r.getString("sender_name"))}
    }
   }})
 }
 suspend fun history(actor:UUID,id:UUID)=db.readOnly {c->
  giftUser(c,actor)
  if(c.queryOne("SELECT owner_id FROM gifts WHERE id=?",id){it.uuid("owner_id")}!=actor)throw AppException.Forbidden("История доступна владельцу")
  JsonArray(c.query("SELECT kind,price,created_at FROM gift_history WHERE gift_id=? ORDER BY id DESC LIMIT 100",id){r->buildJsonObject {put("kind",r.getString(1));put("price",r.getLong(2));put("at",r.getTimestamp(3).toInstant().toString())}})
 }
 suspend fun image(actor:UUID,id:UUID):ByteArray=db.readOnly {c->
  giftUser(c,actor)
  c.queryOne("""SELECT image FROM gift_designs d WHERE d.id=? AND (d.creator_id IS NULL OR d.creator_id=? OR EXISTS
    (SELECT 1 FROM gifts g LEFT JOIN gift_listings l ON l.gift_id=g.id WHERE g.design_id=d.id AND (g.owner_id=? OR g.displayed OR l.id IS NOT NULL)))""",id,actor,actor){it.getBytes(1)}?:throw AppException.NotFound("Изображение недоступно")
 }
 suspend fun act(actor:UUID,body:GiftAction):JsonObject {
  val requestId=giftId(body.id);val request=ApiJson.encodeToString(body)
  if(body.note.length>300 || body.recipient.orEmpty().length>64)throw AppException.BadRequest("Сократите подпись или имя получателя")
  return db.transaction {c->
   c.queryOne("SELECT pg_advisory_xact_lock(71423026)"){true}
   giftUser(c,actor)
   c.queryOne("SELECT request,result FROM gift_operations WHERE actor_id=? AND id=?",actor,requestId){it.getString(1) to it.getString(2)}?.let {
    if(it.first!=request)throw AppException.Conflict("Этот номер операции уже использован с другими данными")
    return@transaction kotlinx.serialization.json.Json.parseToJsonElement(it.second).jsonObject
   }
   val recipient=if(body.action in setOf("SEND","TRANSFER")) c.queryOne("SELECT id FROM users WHERE lower(username)=lower(?) AND deleted_at IS NULL",body.recipient.orEmpty().trim().removePrefix("@")){it.uuid("id")}?:throw AppException.NotFound("Получатель не найден. Укажите логин Messenger") else actor
   // Locks are ordered consistently with balance changes in the rest of the service.
   listOf(actor,recipient).distinct().sortedBy{it.toString()}.forEach {u->c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE",u){true};giftUser(c,u)}
   var id=body.giftId?.let(::giftId)
   if(body.action=="SEND") {
    val design=giftId(body.designId)
    val d=c.queryOne("SELECT * FROM gift_designs WHERE id=? AND enabled AND (creator_id IS NULL OR creator_id=?) FOR UPDATE",design,actor){r->Triple(r.getLong("price"),r.intOrNull("supply"),r.getInt("minted"))}?:throw AppException.NotFound("Подарок недоступен")
    if(body.price!=d.first)throw AppException.Conflict("Цена изменилась. Обновите каталог")
    if(d.second!=null && d.third>=d.second!!)throw AppException.Conflict("Все экземпляры уже выпущены")
    changeBalance(c,actor,actor,-d.first,requestId,"Отправка подарка")
    id=UUID.randomUUID()
    c.update("UPDATE gift_designs SET minted=minted+1 WHERE id=?",design)
    c.update("INSERT INTO gifts(id,design_id,serial,owner_id,sender_id,recipient_id,note,anonymous) VALUES (?,?,?,?,?,?,?,?)",id,design,d.third+1,recipient,actor,recipient,body.note.trim(),body.anonymous)
    record(c,id,actor,recipient,"SEND",d.first)
   } else {
    val target=id?:throw AppException.BadRequest("Выберите подарок")
    val g=c.queryOne("SELECT g.owner_id,d.collectible FROM gifts g JOIN gift_designs d ON d.id=g.design_id WHERE g.id=? FOR UPDATE OF g",target){it.uuid("owner_id") to it.getBoolean("collectible")}?:throw AppException.NotFound("Подарок не найден")
    if(body.action!="BUY" && g.first!=actor)throw AppException.Forbidden("Подарок принадлежит другому пользователю")
    when(body.action) {
     "DISPLAY"->c.update("UPDATE gifts SET displayed=? WHERE id=?",body.displayed,target)
     "LIST"->{
      if(!g.second)throw AppException.BadRequest("Продавать можно только коллекционные подарки")
      if(body.price !in 1..1_000_000)throw AppException.BadRequest("Цена: от 1 до 1 000 000 баллов")
      if(c.queryOne("SELECT 1 FROM gift_listings WHERE gift_id=?",target){true}==true)throw AppException.Conflict("Сначала снимите подарок с продажи")
      c.update("INSERT INTO gift_listings(gift_id,id,seller_id,price) VALUES (?,?,?,?)",target,UUID.randomUUID(),actor,body.price)
     }
     "UNLIST"->c.update("DELETE FROM gift_listings WHERE gift_id=?",target)
     "TRANSFER"->{
      if(!g.second)throw AppException.BadRequest("Передавать можно только коллекционные подарки")
      if(recipient==actor)throw AppException.BadRequest("Вы уже владеете подарком")
      if(c.queryOne("SELECT 1 FROM gift_listings WHERE gift_id=?",target){true}==true)throw AppException.Conflict("Сначала снимите подарок с продажи")
      c.update("UPDATE gifts SET owner_id=?,displayed=false WHERE id=?",recipient,target);record(c,target,actor,recipient,"TRANSFER",0)
     }
     "BUY"->{
      if(!g.second || g.first==actor)throw AppException.BadRequest("Нельзя купить этот подарок")
      giftUser(c,g.first)
      val listing=c.queryOne("SELECT id,price,seller_id FROM gift_listings WHERE gift_id=? FOR UPDATE",target){Triple(it.uuid("id"),it.getLong("price"),it.uuid("seller_id"))}?:throw AppException.Conflict("Подарок уже куплен или снят с продажи")
      if(listing.first!=giftId(body.listingId)||listing.second!=body.price||listing.third!=g.first)throw AppException.Conflict("Предложение изменилось. Обновите список")
      changeBalance(c,actor,actor,-listing.second,requestId,"Покупка коллекционного подарка")
      changeBalance(c,actor,g.first,listing.second,requestId,"Продажа коллекционного подарка")
      c.update("DELETE FROM gift_listings WHERE gift_id=?",target)
      c.update("UPDATE gifts SET owner_id=?,displayed=false WHERE id=?",actor,target);record(c,target,g.first,actor,"BUY",listing.second)
     }
     else->throw AppException.BadRequest("Неизвестное действие")
    }
   }
   val result=buildJsonObject {put("giftId",id.toString());put("ok",true)}
   c.update("INSERT INTO gift_operations(actor_id,id,request,result) VALUES (?,?,?,?)",actor,requestId,request,result.toString())
   result
  }
 }
 private fun changeBalance(c:Connection,actor:UUID,user:UUID,delta:Long,operation:UUID,reason:String) {
  c.update("INSERT INTO account_balances(user_id) VALUES (?) ON CONFLICT DO NOTHING",user)
  val old=c.queryOne("SELECT points,subscription_until FROM account_balances WHERE user_id=? FOR UPDATE",user){it.getLong(1) to it.getTimestamp(2)?.toInstant()}!!
  val total=old.first+delta
  if(total<0)throw AppException.BadRequest("Недостаточно баллов Mango")
  if(total>1_000_000_000_000L)throw AppException.Conflict("Достигнут предел баланса получателя")
  c.update("UPDATE account_balances SET points=? WHERE user_id=?",total,user)
  c.update("INSERT INTO balance_ledger(request_id,actor_id,user_id,request_json,old_points,new_points,old_subscription,new_subscription,reason) VALUES (?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),actor,user,"{\"giftOperation\":\"$operation\"}",old.first,total,old.second,old.second,reason)
 }
 private fun record(c:Connection,id:UUID,from:UUID,to:UUID,kind:String,price:Long) {
  c.update("INSERT INTO gift_history(gift_id,kind,from_id,to_id,price) VALUES (?,?,?,?,?)",id,kind,from,to,price)
  c.update("INSERT INTO notifications(id,user_id,type,payload) VALUES (?,?,'CONVERSATION_EVENT',?::jsonb)",UUID.randomUUID(),to,buildJsonObject {put("title","Новый подарок");put("body","Подарок появился в вашей коллекции Mango");put("giftId",id.toString())}.toString())
 }
 suspend fun generate(actor:UUID,body:GiftDraft):JsonObject {
  val id=giftId(body.id);val name=body.name.trim();val prompt=validateImagePrompt(body.prompt)
  if(name.length !in 1..80)throw AppException.BadRequest("Название: от 1 до 80 символов")
  val existing=db.transaction {c->
   c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE",actor){true};giftUser(c,actor)
   val prior=c.queryOne("SELECT creator_id,name,prompt,status FROM gift_ai_drafts WHERE id=?",id){r->listOf(r.getString(1),r.getString(2),r.getString(3),r.getString(4))}
   if(prior!=null) {
    if(prior.take(3)!=listOf(actor.toString(),name,prompt))throw AppException.Conflict("Номер генерации уже занят")
    if(prior[3]!="READY")throw AppException.Conflict("Запрос уже выполнялся. Обновите каталог; повтор с этим номером не запускает ИИ")
    true
   }else{c.update("INSERT INTO gift_ai_drafts(id,creator_id,name,prompt,status) VALUES (?,?,?,?,'PENDING')",id,actor,name,prompt);false}
  }
  if(!existing)try {
   val response=generator(actor,buildJsonObject {put("id",id.toString());put("prompt",prompt)})
   val raw=Base64.getDecoder().decode(response["image"]!!.jsonPrimitive.content)
   if(raw.size>9_000_000)throw AppException.BadRequest("Изображение слишком большое")
   com.mango.backend.common.Antivirus.scan(raw)
   val png=ImageIO.createImageInputStream(raw.inputStream()).use {input->
    val readers=ImageIO.getImageReaders(input);if(!readers.hasNext())throw AppException.BadRequest("ИИ вернул неверное изображение")
    val reader=readers.next()
    try {reader.input=input;if(reader.getWidth(0) !in 1..2048||reader.getHeight(0) !in 1..2048)throw AppException.BadRequest("Неподдерживаемый размер изображения")
     val source=reader.read(0);val resized=java.awt.image.BufferedImage(512,512,java.awt.image.BufferedImage.TYPE_INT_ARGB)
     resized.createGraphics().let {g->try{g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);g.drawImage(source,0,0,512,512,null)}finally{g.dispose()}}
     java.io.ByteArrayOutputStream().use {out->ImageIO.write(resized,"png",out);out.toByteArray()}
    }finally{reader.dispose()}
   }
   db.transaction {c->giftUser(c,actor);c.update("INSERT INTO gift_designs(id,creator_id,name,art,image,price,collectible,supply) VALUES (?,?,?,'ai',?,100,true,1)",id,actor,name,png);c.update("UPDATE gift_ai_drafts SET status='READY' WHERE id=?",id)}
  }catch(e:Exception){db.transaction {c->c.update("UPDATE gift_ai_drafts SET status='FAILED' WHERE id=? AND status='PENDING'",id)};throw e}
  return buildJsonObject {put("designId",id.toString())}
 }
}

fun Route.giftRoutes(db:Database) {
 val service=GiftService(db)
 authenticate(JWT_AUTH) {
  route("/v1/gifts") {
   get("/catalog") {call.response.headers.append("Cache-Control","no-store");call.respond(service.catalog(callerIdentity().userId))}
   get {val offset=(call.request.queryParameters["offset"]?.toIntOrNull()?:0).coerceIn(0,1000000);val owner=call.request.queryParameters["owner"]?.let(::giftId)
    call.response.headers.append("Cache-Control","no-store");call.respond(service.list(callerIdentity().userId,owner,call.request.queryParameters["market"]=="true",offset))}
   get("/{id}/history") {call.response.headers.append("Cache-Control","no-store");call.respond(service.history(callerIdentity().userId,giftId(call.parameters["id"])))}
   get("/art/{id}") {call.response.headers.append("Cache-Control","no-store");call.respondBytes(service.image(callerIdentity().userId,giftId(call.parameters["id"])),ContentType.Image.PNG)}
   post("/actions") {call.respond(service.act(callerIdentity().userId,call.receive<JsonObject>().giftAction()))}
   post("/generate") {call.respond(service.generate(callerIdentity().userId,call.receive()))}
  }
 }
}
