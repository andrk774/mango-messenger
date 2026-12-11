package com.mango.backend.app

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import java.net.URI
import java.net.Proxy
import java.net.http.HttpClient

class ImageProviderFailureTest {
    private fun body(code: String) = """{"error":{"code":"$code","message":"private-api-key private-prompt"}}""".toByteArray()

    @Test fun imageRequestsUseConfiguredOpenAiProxyWithoutRedirects() {
        val client = imageAiHttpClient("proxy.example.test", "1081")
        val selector = client.proxy().get()
        for (path in listOf("/v1/images/generations", "/v1/models/gpt-image-example")) {
            assertEquals(Proxy.Type.HTTP, selector.select(URI("https://api.openai.com$path")).single().type())
        }
        assertEquals(Proxy.NO_PROXY, selector.select(URI("https://another.example.test/")).single())
        assertEquals(HttpClient.Redirect.NEVER, client.followRedirects())
    }

    @Test fun noProxyIsOptionalButPartialConfigurationFails() {
        assertEquals(Proxy.NO_PROXY, imageAiHttpClient(null, null).proxy().get().select(URI("https://api.openai.com/")).single())
        assertFailsWith<IllegalArgumentException> { imageAiHttpClient("proxy.example.test", null) }
    }

    @Test fun regionDenialHasActionableMessageWithoutProviderDetails() {
        val message = imageProviderFailure(403, body("unsupported_country_region_territory")).message.orEmpty()
        assertContains(message, "регион сервера")
        assertFalse(message.contains("private"))
    }

    @Test fun billingDenialIsNotPresentedAsTransientRateLimit() {
        assertContains(imageProviderFailure(429, body("insufficient_quota")).message.orEmpty(), "оплату")
        assertContains(imageProviderFailure(429, body("rate_limit_exceeded")).message.orEmpty(), "позже")
    }

    @Test fun malformedAndOversizedResponsesNeverLeakProviderPayload() {
        for (body in listOf("<html>private-api-key</html>".toByteArray(), ByteArray(16_385) { 'x'.code.toByte() }, "[]".toByteArray())) {
            val message = imageProviderFailure(503, body).message.orEmpty()
            assertContains(message, "ИИ не создал изображение")
            assertFalse(message.contains("private-api-key"))
        }
    }
}
