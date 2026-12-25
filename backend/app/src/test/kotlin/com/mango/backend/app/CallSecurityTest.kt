package com.mango.backend.app

import com.mango.backend.common.AppException
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.*

class CallSecurityTest {
    @Test fun `standalone environment supplies TURN with short lived credentials`() {
        val env=mapOf("LIVEKIT_URL" to "wss://calls.example.test", "LIVEKIT_API_KEY" to "test-key",
            "LIVEKIT_API_SECRET" to "l".repeat(32), "MANGO_TURN_URLS" to "turn:turn.example.test:3478?transport=udp,turn:turn.example.test:3478?transport=tcp",
            "MANGO_TURN_SECRET" to "t".repeat(32), "MANGO_TURN_RELAY_ONLY" to "true")
        val cfg=CallConfig.load(env::get)
        assertTrue(cfg.configured);assertTrue(cfg.relayOnly);assertEquals(2,cfg.turnUrls.size)
        val now=Instant.parse("2026-11-30T10:00:00Z")
        val ice=turnIce(cfg.turnUrls,cfg.turnSecret,"user-test",now).single().jsonObject
        assertEquals("${now.epochSecond+86400}:user-test",ice["username"]!!.jsonPrimitive.content)
        assertFalse(ice.toString().contains(cfg.turnSecret))
        assertFailsWith<IllegalArgumentException> {CallConfig.load((env+mapOf("MANGO_TURN_SECRET" to "short"))::get)}
        assertFailsWith<IllegalArgumentException> {CallConfig.load((env+mapOf("MANGO_TURN_URLS" to ""))::get)}
        assertFalse(CallConfig.load {null}.configured)
    }
    @Test fun `join grant is short lived room scoped and not administrative`() {
        val config=CallConfig("wss://calls.example.test","test-key","test-secret-".repeat(4));val now=Instant.parse("2026-11-27T10:00:00Z")
        val token=callToken(config,"mango-private-room","device-session","Name",now);val parts=token.split('.')
        val claims=Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(parts[1]))).jsonObject
        assertEquals(now.epochSecond+60,claims["exp"]!!.jsonPrimitive.long)
        val grant=claims["video"]!!.jsonObject
        assertEquals("mango-private-room",grant["room"]!!.jsonPrimitive.content)
        assertEquals(false,grant["canPublishData"]!!.jsonPrimitive.boolean)
        assertEquals(setOf("camera","microphone","screen_share","screen_share_audio"),
            grant["canPublishSources"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertFalse("roomAdmin" in grant);assertFalse("roomCreate" in grant)
        val mac=Mac.getInstance("HmacSHA256");mac.init(SecretKeySpec(config.secret.toByteArray(),"HmacSHA256"))
        assertContentEquals(mac.doFinal((parts[0]+"."+parts[1]).toByteArray()),Base64.getUrlDecoder().decode(parts[2]))
    }
    @Test fun `only secure provider origins or loopback development allowed`() {
        for(url in listOf("ws://public.example.test","https://calls.example.test","wss://user:pass@calls.example.test","wss://calls.example.test/?token=x","wss://calls.example.test/path"))assertFailsWith<AppException.Unavailable>{CallConfig(url,"key","x".repeat(32)).origin()}
        assertEquals("wss://calls.example.test",CallConfig("wss://calls.example.test/","key","x".repeat(32)).origin())
        assertEquals("ws://127.0.0.1:7880",CallConfig("ws://127.0.0.1:7880","key","x".repeat(32)).origin())
        assertFalse(CallConfig("","","").configured)
    }
}
