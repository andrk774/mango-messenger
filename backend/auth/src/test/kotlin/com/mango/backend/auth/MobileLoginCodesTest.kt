package com.mango.backend.auth

import com.mango.backend.common.AppException
import java.time.Instant
import kotlin.test.*

class MobileLoginCodesTest {
    @Test fun proofReplayExpiryAndParallelLogins() {
        var now = Instant.parse("2026-12-01T00:00:00Z")
        val codes = MobileLoginCodes { now }
        val a = "a".repeat(43); val b = "b".repeat(43)
        val first = codes.issue(MobileLoginCodes.challenge(a), "refresh-one")
        val second = codes.issue(MobileLoginCodes.challenge(b), "refresh-two")
        assertFailsWith<AppException.Unauthorized> { codes.redeem(first, b) }
        assertEquals("refresh-one", codes.redeem(first, a))
        assertFailsWith<AppException.Unauthorized> { codes.redeem(first, a) }
        now = now.plusSeconds(120)
        assertFailsWith<AppException.Unauthorized> { codes.redeem(second, b) }
    }
    @Test fun rfc7636Vector() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", MobileLoginCodes.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }
}
