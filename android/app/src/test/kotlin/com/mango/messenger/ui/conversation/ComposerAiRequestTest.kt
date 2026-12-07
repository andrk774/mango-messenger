package com.mango.messenger.ui.conversation

import org.junit.Assert.*
import org.junit.Test

class ComposerAiRequestTest {
    @Test fun `improve sends only the explicit draft within server size limit`() {
        val draft = "я приду в 18:30, заказ 253"
        val request = improveDraftRequest("request", draft)
        assertEquals("chat", request.action)
        assertNull(request.message_id)
        assertTrue(request.history.isEmpty())
        assertTrue(request.prompt.contains(draft))
        assertTrue(improveDraftRequest("limit", "я".repeat(MAX_IMPROVE_TEXT)).prompt.length <= 8192)
    }
    @Test(expected = IllegalArgumentException::class) fun `oversized draft is not silently truncated`() {
        improveDraftRequest("request", "я".repeat(MAX_IMPROVE_TEXT + 1))
    }
}
