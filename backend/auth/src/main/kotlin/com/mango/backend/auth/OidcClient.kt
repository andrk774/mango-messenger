package com.mango.backend.auth

import com.mango.backend.common.FederatedAuthConfig
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jwt.SignedJWT
import com.nimbusds.jwt.proc.DefaultJWTProcessor
import com.nimbusds.oauth2.sdk.id.ClientID
import com.nimbusds.oauth2.sdk.id.Issuer
import com.nimbusds.openid.connect.sdk.Nonce
import com.nimbusds.openid.connect.sdk.validators.IDTokenClaimsVerifier
import com.nimbusds.jose.util.JSONObjectUtils
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Browser code flow only. No provider token is returned to JavaScript or stored in localStorage. */
class OidcClient(private val provider: FederatedAuthConfig.Provider) {
    data class Identity(val issuer: String, val subject: String, val email: String?, val emailVerified: Boolean,
        val sid: String? = null, val issuedAt: Instant = Instant.now(), val authTime: Instant? = null,
        val preferredUsername: String? = null, val name: String? = null)
    data class Logout(val issuer: String, val subject: String?, val sid: String?, val id: String, val issuedAt: Instant)

    fun logoutTarget(returnUri: String): String {
        val uri = endpoint(discovery()["end_session_endpoint"] as? String ?: error("Provider has no logout endpoint"))
        require(uri.query == null)
        return "$uri?client_id=${encode(provider.clientId)}&post_logout_redirect_uri=${encode(returnUri)}"
    }

    fun logoutToken(raw: String): Logout {
        require(raw.length in 1..16384)
        val metadata = discovery()
        return validateLogout(raw, JWKSet.parse(json(endpoint(metadata["jwks_uri"] as String))))
    }

    internal fun validateLogout(raw: String, keys: JWKSet): Logout {
        val jwt = SignedJWT.parse(raw)
        require(jwt.header.algorithm == JWSAlgorithm.RS256)
        val processor = DefaultJWTProcessor<SecurityContext>()
        processor.jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.RS256, ImmutableJWKSet(keys))
        val c = processor.process(jwt, null)
        val now = Instant.now()
        require(c.issuer == provider.issuer.toString() && c.audience == listOf(provider.clientId))
        require(c.issueTime != null && c.issueTime.toInstant() >= now.minusSeconds(300) && c.issueTime.toInstant() <= now.plusSeconds(30))
        require(c.getClaim("nonce") == null && c.jwtid?.length in 1..255)
        val events = c.getJSONObjectClaim("events") ?: error("Missing logout event")
        require(events["http://schemas.openid.net/event/backchannel-logout"] is Map<*, *>)
        val sid = c.getStringClaim("sid")
        require(c.subject?.length in 1..255 || sid?.length in 1..255)
        require(sid == null || sid.length in 1..255)
        require(c.subject == null || c.subject.length in 1..255)
        return Logout(c.issuer, c.subject, sid, c.jwtid, c.issueTime.toInstant())
    }
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS).dns(object : Dns { override fun lookup(host: String): List<InetAddress> =
            // OkHttp connects to these exact resolved addresses; there is no second DNS lookup.
            (if (provider.localIp != null && host == provider.issuer.host) listOf(InetAddress.getByName(provider.localIp)) else InetAddress.getAllByName(host).toList()).also { addresses ->
                require(addresses.isNotEmpty() && addresses.all { publicAddress(it) || (host == provider.issuer.host && it.hostAddress == provider.localIp) }) { "OIDC address is not public" }
            }
        }).apply {
            provider.localCaFile?.let { file ->
                val certificates = java.io.File(file).inputStream().use { java.security.cert.CertificateFactory.getInstance("X.509").generateCertificates(it) }
                val store = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply { load(null); certificates.forEachIndexed { i, cert -> setCertificateEntry("local-$i",cert) } }
                val factory = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
                val trust = factory.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().single()
                val ssl = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null,arrayOf(trust),null) }
                sslSocketFactory(ssl.socketFactory,trust)
            }
        }.build()

    private fun endpoint(value: String): URI = URI(value).also {
        require(it.scheme == "https" && it.host == provider.issuer.host &&
            it.userInfo == null && it.fragment == null && (it.port == -1 || it.port == 443)) {
            "OIDC endpoint must use the configured HTTPS issuer host"
        }
    }

    private fun json(uri: URI, form: FormBody? = null): Map<String, Any> {
        val request = Request.Builder().url(endpoint(uri.toString()).toURL())
            .header("Accept", "application/json").apply { if (form != null) post(form) }.build()
        return http.newCall(request).execute().use { response ->
            require(response.code == 200) { "OIDC provider request failed" }
            val body = response.body ?: error("OIDC empty response")
            require(body.contentLength() <= 1_048_576) { "OIDC response too large" }
            val bytes = body.byteStream().readNBytes(1_048_577)
            require(bytes.size <= 1_048_576) { "OIDC response too large" }
            JSONObjectUtils.parse(String(bytes, Charsets.UTF_8))
        }
    }

    private fun discovery(): Map<String, Any> = json(URI(provider.issuer.toString().trimEnd('/') + "/.well-known/openid-configuration"))
        .also { require(it["issuer"] == provider.issuer.toString()) { "OIDC issuer mismatch" } }

    fun authorize(callback: String, state: String, nonce: String, verifier: String, reauthenticate: Boolean = false): String {
        val metadata = discovery()
        val auth = endpoint(metadata["authorization_endpoint"] as String)
        require(auth.query == null) { "OIDC authorization endpoint cannot contain a query" }
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        return auth.toString() + "?" + (mapOf("response_type" to "code", "client_id" to provider.clientId,
            "redirect_uri" to callback, "scope" to provider.scopes.joinToString(" "), "state" to state,
            "nonce" to nonce, "code_challenge" to challenge, "code_challenge_method" to "S256") + if (reauthenticate) mapOf("max_age" to "0", "prompt" to "login") else emptyMap())
            .entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }
    }

    fun redeem(callback: String, code: String, nonce: String, verifier: String): Identity {
        require(code.length in 1..8192)
        val metadata = discovery()
        val token = json(endpoint(metadata["token_endpoint"] as String), FormBody.Builder()
            .add("grant_type", "authorization_code").add("code", code).add("redirect_uri", callback)
            .add("client_id", provider.clientId).add("client_secret", provider.clientSecret)
            .add("code_verifier", verifier).build())
        return validateToken(token["id_token"] as? String ?: error("OIDC ID token missing"),
            JWKSet.parse(json(endpoint(metadata["jwks_uri"] as String))), nonce)
    }

    internal fun validateToken(raw: String, keys: JWKSet, nonce: String): Identity {
        val jwt = SignedJWT.parse(raw)
        require(jwt.header.algorithm == JWSAlgorithm.RS256) { "Only RS256 ID tokens are accepted" }
        val processor = DefaultJWTProcessor<SecurityContext>()
        processor.jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.RS256, ImmutableJWKSet(keys))
        val claims = processor.process(jwt, null)
        val verifierClaims = IDTokenClaimsVerifier(Issuer(provider.issuer.toString()), ClientID(provider.clientId), Nonce(nonce), 30)
        verifierClaims.verify(claims, null)
        val azp = claims.getStringClaim("azp")
        require((azp == null || azp == provider.clientId) && (claims.audience.size <= 1 || azp == provider.clientId)) { "OIDC authorized party mismatch" }
        require(claims.expirationTime != null && claims.expirationTime.toInstant().isAfter(Instant.now()))
        require(claims.notBeforeTime == null || !claims.notBeforeTime.toInstant().isAfter(Instant.now().plusSeconds(30)))
        require(claims.subject?.length in 1..255)
        return Identity(provider.issuer.toString(), claims.subject, claims.getStringClaim("email"),
            claims.getBooleanClaim("email_verified") == true, claims.getStringClaim("sid"), claims.issueTime.toInstant(), claims.getDateClaim("auth_time")?.toInstant(),
            claims.getStringClaim("preferred_username"), claims.getStringClaim("name")
                ?: listOfNotNull(claims.getStringClaim("given_name"), claims.getStringClaim("family_name")).joinToString(" ").ifBlank { null })
    }

    companion object {
        fun random(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
        internal fun publicAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                address.isSiteLocalAddress || address.isMulticastAddress) return false
            val b = address.address.map { it.toInt() and 255 }
            if (b.size == 16) return b[0] in 0x20..0x3f // global unicast only, excludes ULA and mapped IPv4
            return b.size == 4 && b[0] !in setOf(0, 127, 169, 192, 198, 203) && b[0] < 224 &&
                !(b[0] == 100 && b[1] in 64..127)
        }
    }
}
