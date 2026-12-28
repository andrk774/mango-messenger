package com.mango.messenger.ui.conversation

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class DraftAttachmentStateTest {
    @Test fun restoredSelectionPreservesUserOrderAndSkipsInvalidDuplicates() {
        fun entry(id: Int) = """{"uri":"content://files/$id","name":"$id.pdf","mime":"application/pdf","size":123} """
        val saved = listOf(entry(9), "invalid", entry(2), entry(9), entry(8))
        val files = restoreDraftAttachments(saved)
        assertEquals(listOf("9.pdf", "2.pdf", "8.pdf"), files.map { it.name })
        assertEquals(123L, files.first().size)
        assertEquals(20, restoreDraftAttachments((0..24).map(::entry)).size)
    }
}
