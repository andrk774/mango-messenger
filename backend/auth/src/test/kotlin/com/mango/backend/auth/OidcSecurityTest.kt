package com.mango.backend.auth

import com.mango.backend.common.FederatedAuthConfig
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.net.URI
import java.time.Instant
import java.util.Date
import kotlin.test.*

class OidcSecurityTest {
    private val key = RSAKeyGenerator(2048).keyID("test").generate()
    private val issuer = "https://id.example.org/realms/test"
    private val client = OidcClient(FederatedAuthConfig.Provider(URI(issuer), "messenger", "secret", setOf("openid")))
    private fun token(change: JWTClaimsSet.Builder.() -> Unit = {}): String {
        val claims = JWTClaimsSet.Builder().issuer(issuer).subject("immutable-sub").audience("messenger")
            .issueTime(Date.from(Instant.now())).expirationTime(Date.from(Instant.now().plusSeconds(300)))
            .claim("nonce", "nonce").claim("email", "a@example.org").claim("email_verified", true)
            .apply(change).build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims)
            .apply { sign(RSASSASigner(key)) }.serialize()
    }
    @Test fun validIdentity() {
        val identity = client.validateToken(token(), JWKSet(key.toPublicJWK()), "nonce")
        assertEquals("immutable-sub", identity.subject)
        assertTrue(identity.emailVerified)
    }
    @Test fun verifiedProfileClaimsAndNames() {
        val identity = client.validateToken(token {
            claim("preferred_username", "andrk774@gmail.com")
            claim("given_name", "Andrei"); claim("family_name", "Karnaukhov")
        }, JWKSet(key.toPublicJWK()), "nonce")
        assertEquals("andrk774gmailcom", MangoProfile.username(identity))
        assertEquals("Andrei Karnaukhov", MangoProfile.displayName(identity))
        assertEquals("mango_user", MangoProfile.username(identity.copy(preferredUsername = "Я", email = null)))
        assertEquals(32, MangoProfile.username(identity.copy(preferredUsername = "a".repeat(100))).length)
        assertEquals(80, MangoProfile.displayName(identity.copy(name = "b".repeat(100))).length)
    }
    @Test fun rejectsWrongIssuerAudienceNonceAndTime() {
        val invalid = listOf(token { issuer("https://other.example.org") }, token { audience("other") },
            token { claim("nonce", "other") }, token { expirationTime(Date.from(Instant.now().minusSeconds(120))) },
            token { notBeforeTime(Date.from(Instant.now().plusSeconds(120))) }, token { subject("") })
        invalid.forEach { raw -> assertFails { client.validateToken(raw, JWKSet(key.toPublicJWK()), "nonce") } }
    }
    @Test fun rejectsWrongSignatureAndAuthorizedParty() {
        assertFails { client.validateToken(token(), JWKSet(RSAKeyGenerator(2048).keyID("test").generate().toPublicJWK()), "nonce") }
        assertFails { client.validateToken(token { audience(listOf("messenger", "other")); claim("azp", "other") }, JWKSet(key.toPublicJWK()), "nonce") }
    }
    @Test fun stateIsBoundToBrowserAndProviderAndSingleUse() {
        val flow = FederatedBrowserFlow()
        val state = flow.put(FederatedBrowserFlow.Pending("mango", "browser", "nonce", "verifier"))
        assertFails { flow.take(state, "other", "mango") }
        assertFails { flow.take(state, "browser", "custom") }
        assertEquals("nonce", flow.take(state, "browser", "mango").nonce)
        assertFails { flow.take(state, "browser", "mango") }
        val expired = flow.put(FederatedBrowserFlow.Pending("mango", "browser", "nonce", "verifier", Instant.now().minusSeconds(1)))
        assertFails { flow.take(expired, "browser", "mango") }
    }
    @Test fun logoutRequiresSignedScopedRecentEventWithoutNonce() {
        fun logout(change: JWTClaimsSet.Builder.() -> Unit = {}) = token {
            claim("nonce", null); jwtID("logout-1"); claim("sid","session-1")
            claim("events",mapOf("http://schemas.openid.net/event/backchannel-logout" to emptyMap<String,String>()))
            change()
        }
        val keys = JWKSet(key.toPublicJWK())
        assertEquals("session-1",client.validateLogout(logout(),keys).sid)
        listOf(logout { claim("nonce","bad") },logout { issuer("https://evil.example") },
            logout { audience("other") },logout { issueTime(Date.from(Instant.now().minusSeconds(600))) },
            logout { claim("events",emptyMap<String,String>()) },logout { subject(null); claim("sid",null) },
            logout { jwtID(null) }).forEach { assertFails { client.validateLogout(it,keys) } }
    }
}
