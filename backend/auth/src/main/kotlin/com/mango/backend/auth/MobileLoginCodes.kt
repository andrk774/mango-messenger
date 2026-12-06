package com.mango.backend.auth

import com.mango.backend.common.AppException
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64

/** One-use PKCE handoff; restarting this process intentionally cancels pending logins. */
class MobileLoginCodes(private val now: () -> Instant = { Instant.now() }) {
    private data class Entry(val challenge: String, val refresh: String, val expires: Instant)
    private val entries = mutableMapOf<String, Entry>()
    @Synchronized fun issue(challenge: String, refresh: String): String {
        require(challenge.matches(Regex("[A-Za-z0-9_-]{43}")))
        entries.entries.removeIf { !it.value.expires.isAfter(now()) }
        if (entries.size >= 1000) throw AppException.Forbidden("Too many pending logins")
        return OidcClient.random().also { entries[it] = Entry(challenge, refresh, now().plusSeconds(120)) }
    }
    @Synchronized fun redeem(code: String, verifier: String): String {
        val e = entries[code] ?: throw AppException.Unauthorized("Start Mango ID sign-in again")
        if (!e.expires.isAfter(now())) { entries.remove(code); throw AppException.Unauthorized("Login expired") }
        if (!verifier.matches(Regex("[A-Za-z0-9_-]{43,128}")) ||
            !MessageDigest.isEqual(e.challenge.toByteArray(), challenge(verifier).toByteArray()))
            throw AppException.Unauthorized("Invalid login proof")
        entries.remove(code)
        return e.refresh
    }
    companion object {
        fun challenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }
}
