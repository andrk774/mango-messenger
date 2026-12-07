package com.mango.backend.common

import java.net.URI

/** Configuration contract for the federation rollout. Secrets must never enter logs or public DTOs. */
class FederatedAuthConfig private constructor(
    val mode: Mode,
    val mango: Provider?,
    val custom: Provider?,
    val autoLogin: Boolean,
    val accountLinking: Boolean,
    val publicOrigin: URI,
) {
    enum class Mode { STANDALONE, HYBRID, ECOSYSTEM }
    class Provider(val issuer: URI, val clientId: String, val clientSecret: String, val scopes: Set<String>, val localIp: String? = null, val localCaFile: String? = null) {
        override fun toString() = "Provider([redacted])"
    }
    val localLoginAllowed: Boolean get() = mode != Mode.ECOSYSTEM

    companion object {
        fun load(env: (String) -> String? = System::getenv): FederatedAuthConfig {
            fun flag(key: String): Boolean = env(key)?.let {
                require(it == "true" || it == "false") { "$key must be true or false" }
                it == "true"
            } ?: false
            val mode = env("AUTH_MODE")?.let {
                require(it in setOf("standalone", "hybrid", "ecosystem")) { "Invalid AUTH_MODE" }
                Mode.valueOf(it.uppercase())
            } ?: Mode.STANDALONE
            val ecosystem = flag("ECOSYSTEM_ENABLED")
            val mangoEnabled = flag("MANGO_ID_ENABLED")
            val customEnabled = flag("CUSTOM_OIDC_ENABLED")
            val auto = flag("SSO_AUTO_LOGIN")
            val linking = flag("ACCOUNT_LINKING_ENABLED")

            require(!mangoEnabled || ecosystem) { "Mango ID requires ECOSYSTEM_ENABLED" }
            require(mode != Mode.STANDALONE || !mangoEnabled) { "Standalone cannot enable Mango ID" }
            require(mode != Mode.ECOSYSTEM || mangoEnabled) { "Ecosystem requires Mango ID" }
            require(mode != Mode.ECOSYSTEM || !customEnabled) { "Ecosystem custom providers belong in the identity broker" }
            require(!auto || mangoEnabled || customEnabled) { "SSO_AUTO_LOGIN requires a provider" }
            require(!linking || mangoEnabled || customEnabled) { "ACCOUNT_LINKING_ENABLED requires a provider" }
            fun provider(prefix: String, enabled: Boolean): Provider? {
                if (!enabled) return null
                fun required(suffix: String) = env("${prefix}_$suffix")?.takeIf { it.isNotBlank() }
                    ?: error("${prefix}_$suffix is required")
                val issuer = try { URI(required("ISSUER")) } catch (_: Exception) {
                    error("${prefix}_ISSUER is not a valid URI")
                }
                require(issuer.scheme == "https" && !issuer.host.isNullOrBlank() && issuer.userInfo == null &&
                    issuer.fragment == null && issuer.query == null && (issuer.port == -1 || issuer.port == 443)) {
                    "${prefix}_ISSUER must be an HTTPS issuer without credentials, query, fragment or custom port"
                }
                val scopes = (env("${prefix}_SCOPES") ?: "openid profile email").split(' ').filter { it.isNotBlank() }.toSet()
                require("openid" in scopes) { "${prefix}_SCOPES must include openid" }
                require(env("${prefix}_PKCE") in setOf(null, "true")) { "PKCE must be true" }
                val local = env("OIDC_LOCAL_ISSUER") == issuer.toString()
                val ip = if (local) env("OIDC_LOCAL_IP") else null
                val ca = if (local) env("OIDC_LOCAL_CA_FILE") else null
                require(!local || (ip != null && ip.matches(Regex("[0-9.]+")) && !ca.isNullOrBlank())) { "Local OIDC requires exact IPv4 and CA file" }
                return Provider(issuer, required("CLIENT_ID"), required("CLIENT_SECRET"), scopes, ip, ca)
            }
            val origin = URI(env("MANGO_PUBLIC_ORIGIN") ?: "https://messenger.mangoecosystem.ru")
            require(origin.scheme == "https" && !origin.host.isNullOrBlank() && origin.userInfo == null &&
                origin.query == null && origin.fragment == null && origin.path.isNullOrEmpty() && origin.port == -1) { "MANGO_PUBLIC_ORIGIN must be an HTTPS origin" }
            return FederatedAuthConfig(mode, provider("MANGO_ID", mangoEnabled), provider("CUSTOM_OIDC", customEnabled), auto, linking, origin)
        }
    }
}
