package com.mango.backend.common

import org.junit.jupiter.api.Test
import kotlin.test.*

class FederatedAuthConfigTest {
    private fun load(vararg entries: Pair<String, String>) = FederatedAuthConfig.load(entries.toMap()::get)
    @Test fun `default stays independent`() {
        val config = load()
        assertEquals(FederatedAuthConfig.Mode.STANDALONE, config.mode)
        assertTrue(config.localLoginAllowed)
        assertNull(config.mango)
        assertNull(config.custom)
    }
    @Test fun `unknown modes and malformed flags fail closed`() {
        assertFailsWith<IllegalArgumentException> { load("AUTH_MODE" to "ecosystm") }
        assertFailsWith<IllegalArgumentException> { load("MANGO_ID_ENABLED" to "yes") }
        assertFailsWith<IllegalArgumentException> { load("SSO_AUTO_LOGIN" to "true") }
    }
    @Test fun `ecosystem cannot silently fall back to local`() {
        assertFailsWith<IllegalArgumentException> { load("AUTH_MODE" to "ecosystem") }
    }
    @Test fun `standalone can use independent oidc without mango`() {
        val config = load("CUSTOM_OIDC_ENABLED" to "true", "CUSTOM_OIDC_ISSUER" to "https://identity.example/realm",
            "CUSTOM_OIDC_CLIENT_ID" to "messenger", "CUSTOM_OIDC_CLIENT_SECRET" to "secret")
        assertTrue(config.localLoginAllowed)
        assertNotNull(config.custom)
        assertFalse(config.custom.toString().contains("secret"))
    }
    @Test fun `unsafe issuer syntax rejected without leaking supplied value`() {
        for (issuer in listOf("http://identity.example", "https://user:password@identity.example", "https://identity.example/#x", "https://identity.example/?token=x")) {
            assertFailsWith<IllegalArgumentException> {
                load("CUSTOM_OIDC_ENABLED" to "true", "CUSTOM_OIDC_ISSUER" to issuer,
                    "CUSTOM_OIDC_CLIENT_ID" to "messenger", "CUSTOM_OIDC_CLIENT_SECRET" to "secret")
            }
        }
    }
}
