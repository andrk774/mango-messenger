package com.mango.backend.auth

/** Only used after signature, issuer, audience and nonce validation. */
internal object MangoProfile {
    fun username(identity: OidcClient.Identity): String {
        val source = identity.preferredUsername?.takeIf { it.isNotBlank() }
            ?: identity.email?.substringBefore('@').orEmpty()
        val clean = source.replace(Regex("[^A-Za-z0-9_]"), "").take(32)
        return clean.takeIf { it.length >= 3 } ?: "mango_user"
    }

    fun displayName(identity: OidcClient.Identity): String =
        identity.name?.trim()?.takeIf { it.isNotEmpty() }?.take(80) ?: username(identity)
}
