package com.mango.messenger.ui.misc

import com.mango.core.network.api.InboxNotice
import com.mango.core.network.api.NoticePage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCenterTest {
    private val twoPages = NoticePage(
        items = List(60) { InboxNotice(it.toString(), false, false, "Test", "", "2026-12-26T06:15:00Z") },
        unread = 84, hasMore = true,
    )

    @Test fun readingOnSecondPagePreservesCursorAndIsIdempotent() {
        val page = twoPages.afterAction("read", "45", false).afterAction("read", "45", false)
        assertEquals(60, page.items.size)
        assertEquals("59", page.items.last().id)
        assertTrue(page.items[45].read)
        assertEquals(83, page.unread)
        assertTrue(page.hasMore)
    }

    @Test fun removingReadItemKeepsUnreadTotalAndOtherPages() {
        val page = twoPages.afterAction("read", "45", false)
        val removed = page.afterAction("remove", "45", false)
        assertEquals(83, removed.unread)
        assertEquals(59, removed.items.size)
        assertEquals(removed, page.afterAction("clearRead", null, false))
    }

    @Test fun unreadFilterRemovesReadItemsAndStopsAtZero() {
        val page = twoPages.afterAction("read", "15", true)
        assertEquals(83, page.unread)
        assertTrue(page.items.none { it.id == "15" })
        val done = page.afterAction("readAll", null, true)
        assertTrue(done.items.isEmpty())
        assertEquals(0, done.unread)
        assertFalse(done.hasMore)
    }
}
