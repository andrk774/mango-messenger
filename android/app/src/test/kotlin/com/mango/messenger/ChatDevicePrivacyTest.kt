package com.mango.messenger

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDevicePrivacyTest {
    @Test fun clipIdentityAndDeadline() {
        val copy = CopyLease("a", 60_000L)
        assertFalse(copy.shouldClear(59_999L, "a"))
        assertTrue(copy.shouldClear(60_000L, "a"))
        assertFalse(copy.shouldClear(80_000L, null))
        assertFalse(copy.shouldClear(80_000L, "replacement"))
    }

    @Test fun notificationPolicy() {
        for (preview in listOf(false, true)) for (mirror in listOf(false, true)) {
            val secret = ChatNoticePolicy(true, mirror, preview)
            assertTrue(secret.localOnly)
            assertFalse(secret.showText)
            assertFalse(secret.allowQuickActions)
            val standard = ChatNoticePolicy(false, mirror, preview)
            assertTrue(standard.localOnly == !mirror)
            assertTrue(standard.showText == preview)
            assertTrue(standard.allowQuickActions)
        }
    }
}
