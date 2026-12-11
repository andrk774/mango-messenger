package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import io.ktor.http.*
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.sql.Connection
import java.util.Base64
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.math.max

private const val STICKER_SIZE = 10 * 1024 * 1024
private const val STICKER_JSON_SIZE = 14 * 1024 * 1024
@Serializable data class StickerCreate(val id:String, val title:String, val image:String)
@Serializable data class StickerItem(val id:String, val title:String, val mimeType:String, val size:Long, val createdAt:String)
@Serializable data class StickerList(val items:List<StickerItem>)
@Serializable data class StickerImage(val image:String, val mimeType:String)
internal data class CanonicalSticker(val bytes:ByteArray, val thumbnail:ByteArray, val mime:String)

private fun Connection.stickerUser(user:UUID) {
    if(isBlocked(user) || queryOne("SELECT email_verified AND deleted_at IS NULL FROM users WHERE id=?",user){it.getBoolean(1)}!=true)
        throw AppException.Forbidden("Подтвердите email для использования стикеров")
}

internal fun canonicalSticker(encoded:String):CanonicalSticker {
    if(encoded.length !in 1..((STICKER_SIZE+2)/3*4))throw AppException.PayloadTooLarge("Выберите PNG, JPEG или GIF до 10 МБ")
    try {
        val bytes=Base64.getDecoder().decode(encoded)
        if(bytes.size>STICKER_SIZE)throw AppException.PayloadTooLarge("Размер стикера превышает 10 МБ")
        com.mango.backend.common.Antivirus.scan(bytes)
        return ImageIO.createImageInputStream(bytes.inputStream()).use {input ->
            val readers=ImageIO.getImageReaders(input)
            require(readers.hasNext())
            val reader=readers.next()
            try {
                reader.input=input
                val format=reader.formatName.lowercase()
                require(format in setOf("png","jpeg","gif"))
                val width=reader.getWidth(0);val height=reader.getHeight(0)
                require(width in 1..2048 && height in 1..2048)
                if(format=="gif") {
                    val frames=reader.getNumImages(true)
                    require(frames in 1..200 && bytes.size>=10)
                    val canvasWidth=(bytes[6].toInt() and 255) or ((bytes[7].toInt() and 255) shl 8)
                    val canvasHeight=(bytes[8].toInt() and 255) or ((bytes[9].toInt() and 255) shl 8)
                    require(canvasWidth in 1..2048 && canvasHeight in 1..2048)
                    require(canvasWidth.toLong()*canvasHeight*frames<=16_000_000)
                    var pixels=0L
                    for(i in 0 until frames){
                        val w=reader.getWidth(i);val h=reader.getHeight(i)
                        require(w in 1..2048 && h in 1..2048);pixels+=w.toLong()*h
                        require(pixels<=16_000_000)
                    }
                }
                val source=reader.read(0)
                val ratio=160.0/max(width,height)
                val thumb=BufferedImage(max(1,(width*ratio).toInt()),max(1,(height*ratio).toInt()),BufferedImage.TYPE_INT_ARGB)
                thumb.createGraphics().let {g -> try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    g.drawImage(source,0,0,thumb.width,thumb.height,null)
                }finally{g.dispose()} }
                val thumbnail=ByteArrayOutputStream().use {out -> check(ImageIO.write(thumb,"png",out));out.toByteArray()}
                // Preserve GIF animation. Other formats are re-encoded without metadata.
                val result=if(format=="gif")bytes else ByteArrayOutputStream().use {out -> check(ImageIO.write(source,format,out));out.toByteArray()}
                if(result.size>STICKER_SIZE)throw AppException.PayloadTooLarge("Размер стикера превышает 10 МБ")
                CanonicalSticker(result,thumbnail,"image/$format")
            }finally{reader.dispose()}
        }
    }catch(e:AppException){throw e}
    catch(_:Exception){throw AppException.BadRequest("Нужен PNG, JPEG или GIF до 2048 × 2048; GIF — до 200 кадров и 16 млн пикселей суммарно")}
}

fun Route.stickerRoutes(db:Database) {
    authenticate(JWT_AUTH) {
        route("/v1/stickers") {
            get {
                val user=callerIdentity().userId
                call.response.header(HttpHeaders.CacheControl,"no-store")
                call.respond(db.readOnly {c -> c.stickerUser(user)
                    StickerList(c.query("SELECT id,title,mime_type,octet_length(image),created_at FROM personal_stickers WHERE owner_id=? ORDER BY created_at DESC,id",user){r ->
                        StickerItem(r.getString(1),r.getString(2),r.getString(3),r.getLong(4),r.getTimestamp(5).toInstant().toString())
                    })
                })
            }
            post {
                val user=callerIdentity().userId
                db.readOnly {it.stickerUser(user)}
                // Bound chunked requests as well as Content-Length before JSON allocation.
                val bodyBytes=ByteArrayOutputStream().use {out ->
                    val channel=call.receiveChannel();val buffer=ByteArray(8192)
                    while(true){val count=channel.readAvailable(buffer,0,buffer.size);if(count<0)break
                        if(out.size()+count>STICKER_JSON_SIZE)throw AppException.PayloadTooLarge("Запрос превышает 14 МБ")
                        out.write(buffer,0,count)
                    };out.toByteArray()
                }
                val body=try{ApiJson.decodeFromString<StickerCreate>(bodyBytes.toString(Charsets.UTF_8))}
                    catch(_:SerializationException){throw AppException.BadRequest("Некорректный стикер")}
                val id=body.id.toUuidOrNull()?:throw AppException.BadRequest("Некорректный ID стикера")
                val title=body.title.trim()
                if(title.length !in 1..64)throw AppException.BadRequest("Название: от 1 до 64 символов")
                val image=withContext(Dispatchers.IO){canonicalSticker(body.image)}
                db.transaction {c ->
                    c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE",user){true};c.stickerUser(user)
                    val old=c.queryOne("SELECT owner_id,title,image FROM personal_stickers WHERE id=?",id){r->Triple(r.getObject(1,UUID::class.java),r.getString(2),r.getBytes(3))}
                    if(old!=null){
                        if(old.first!=user)throw AppException.NotFound("Стикер")
                        if(old.second!=title||!old.third.contentEquals(image.bytes))throw AppException.Conflict("Этот ID уже занят другим стикером")
                    }else{
                        val usage=c.queryOne("SELECT count(*),coalesce(sum(octet_length(image)),0) FROM personal_stickers WHERE owner_id=?",user){r->r.getInt(1) to r.getLong(2)}!!
                        if(usage.first>=100||usage.second+image.bytes.size>50L*1024*1024)throw AppException.BadRequest("В наборе можно хранить до 100 стикеров общим размером до 50 МБ")
                        c.update("INSERT INTO personal_stickers(id,owner_id,title,mime_type,image,thumbnail) VALUES (?,?,?,?,?,?)",id,user,title,image.mime,image.bytes,image.thumbnail)
                    }
                }
                call.respond(HttpStatusCode.NoContent)
            }
            get("/{id}/image") {
                val user=callerIdentity().userId
                val id=call.parameters["id"]?.toUuidOrNull()?:throw AppException.NotFound("Стикер")
                val thumb=call.request.queryParameters["thumbnail"]=="true"
                val result=db.readOnly {c -> c.stickerUser(user)
                    c.queryOne("SELECT ${if(thumb) "thumbnail" else "image"},mime_type FROM personal_stickers WHERE id=? AND owner_id=?",id,user){r->
                        StickerImage(Base64.getEncoder().encodeToString(r.getBytes(1)),if(thumb)"image/png" else r.getString(2))
                    }?:throw AppException.NotFound("Стикер")
                }
                call.response.header(HttpHeaders.CacheControl,"no-store");call.respond(result)
            }
            delete("/{id}") {
                val user=callerIdentity().userId
                val id=call.parameters["id"]?.toUuidOrNull()?:throw AppException.NotFound("Стикер")
                db.transaction {c -> c.stickerUser(user)
                    c.update("DELETE FROM personal_stickers WHERE id=? AND owner_id=?",id,user)
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
