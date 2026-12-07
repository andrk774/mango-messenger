package com.mango.backend.app

import com.mango.backend.common.*
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.*

class StickerIntegrationTest:IntegrationTestBase() {
    @BeforeEach fun clean()=resetDatabase()
    private fun image(format:String="png",width:Int=16):String=ByteArrayOutputStream().use {out ->
        ImageIO.write(BufferedImage(width,16,BufferedImage.TYPE_INT_RGB),format,out)
        Base64.getEncoder().encodeToString(out.toByteArray())
    }
    @Test fun `private library has retry safe creation and owner only images and deletion`()=withApp {client ->
        val a=client.newUser("sticker-a@example.com","stickera")
        val b=client.newUser("sticker-b@example.com","stickerb")
        val request=StickerCreate(UUID.randomUUID().toString(),"Fox",image())
        assertEquals(HttpStatusCode.Unauthorized,client.get("/v1/stickers").status)
        suspend fun add(token:String,body:StickerCreate)=client.post("/v1/stickers") {bearerAuth(token);contentType(ContentType.Application.Json);setBody(body)}
        repeat(2){assertEquals(HttpStatusCode.NoContent,add(a.accessToken,request).status)}
        assertEquals(HttpStatusCode.Conflict,add(a.accessToken,request.copy(title="Other")).status)
        assertEquals(HttpStatusCode.NotFound,add(b.accessToken,request).status)
        val list=client.get("/v1/stickers"){bearerAuth(a.accessToken)}.body<StickerList>()
        assertEquals(1,list.items.size);assertEquals("Fox",list.items.single().title)
        assertTrue(client.get("/v1/stickers"){bearerAuth(b.accessToken)}.body<StickerList>().items.isEmpty())
        assertEquals(HttpStatusCode.NotFound,client.get("/v1/stickers/${request.id}/image"){bearerAuth(b.accessToken)}.status)
        val original=client.get("/v1/stickers/${request.id}/image"){bearerAuth(a.accessToken)}
        assertEquals("no-store",original.headers[HttpHeaders.CacheControl])
        assertEquals("image/png",original.body<StickerImage>().mimeType)
        val thumb=client.get("/v1/stickers/${request.id}/image?thumbnail=true"){bearerAuth(a.accessToken)}.body<StickerImage>()
        assertEquals(160,ImageIO.read(Base64.getDecoder().decode(thumb.image).inputStream()).width)
        client.delete("/v1/stickers/${request.id}"){bearerAuth(b.accessToken)}
        assertEquals(HttpStatusCode.OK,client.get("/v1/stickers/${request.id}/image"){bearerAuth(a.accessToken)}.status)
        repeat(2){assertEquals(HttpStatusCode.NoContent,client.delete("/v1/stickers/${request.id}"){bearerAuth(a.accessToken)}.status)}
        assertTrue(client.get("/v1/stickers"){bearerAuth(a.accessToken)}.body<StickerList>().items.isEmpty())
        assertEquals(HttpStatusCode.NotFound,client.get("/v1/stickers/${request.id}/image"){bearerAuth(a.accessToken)}.status)
    }
    @Test fun `invalid content dimensions title and body size are rejected`()=withApp {client ->
        val a=client.newUser("sticker-invalid@example.com","stickerinvalid")
        val request=StickerCreate(UUID.randomUUID().toString(),"Fox",image())
        suspend fun add(body:StickerCreate)=client.post("/v1/stickers"){bearerAuth(a.accessToken);contentType(ContentType.Application.Json);setBody(body)}
        for(bad in listOf(request.copy(title="  "),request.copy(title="x".repeat(65)),request.copy(id="invalid"),request.copy(image="not an image"),request.copy(image=image(width=2049))))
            assertEquals(HttpStatusCode.BadRequest,add(bad).status)
        assertEquals(HttpStatusCode.PayloadTooLarge,client.post("/v1/stickers"){bearerAuth(a.accessToken);contentType(ContentType.Application.Json);setBody("x".repeat(14*1024*1024+1))}.status)
        assertTrue(client.get("/v1/stickers"){bearerAuth(a.accessToken)}.body<StickerList>().items.isEmpty())
    }
    @Test fun `library capacity and blocked user are enforced by server`()=withApp {client ->
        val a=client.newUser("sticker-limit@example.com","stickerlimit")
        postgres.createConnection("").use {c ->
            c.update("INSERT INTO personal_stickers(id,owner_id,title,mime_type,image,thumbnail) SELECT gen_random_uuid(),id,'fixture','image/png',decode('00','hex'),decode('00','hex') FROM users CROSS JOIN generate_series(1,100) WHERE username='stickerlimit'")
        }
        assertEquals(HttpStatusCode.BadRequest,client.post("/v1/stickers"){bearerAuth(a.accessToken);contentType(ContentType.Application.Json);setBody(StickerCreate(UUID.randomUUID().toString(),"Fox",image()))}.status)
        postgres.createConnection("").use {c ->c.update("INSERT INTO user_blocks(user_id,actor_id,reason) SELECT id,id,'test' FROM users WHERE username='stickerlimit'")}
        // Global authentication revokes blocked accounts before route permissions.
        assertEquals(HttpStatusCode.Unauthorized,client.get("/v1/stickers"){bearerAuth(a.accessToken)}.status)
    }
    @Test fun `GIF and JPEG stay supported while unrecognized images are rejected`() {
        for(format in listOf("png","jpeg","gif")) {
            val original=image(format);val result=canonicalSticker(original)
            assertEquals("image/$format",result.mime)
            if(format=="gif")assertContentEquals(Base64.getDecoder().decode(original),result.bytes)
            assertNotNull(ImageIO.read(result.thumbnail.inputStream()))
        }
        assertFailsWith<AppException.BadRequest>{canonicalSticker(Base64.getEncoder().encodeToString("<svg/>".toByteArray()))}
    }
}
