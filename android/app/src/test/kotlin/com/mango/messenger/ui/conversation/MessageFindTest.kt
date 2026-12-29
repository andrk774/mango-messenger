package com.mango.messenger.ui.conversation

import com.mango.core.model.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MessageFindTest {
    private val row = FoundMessage("msg", "Ольга", "План https://example.test/meeting",
        Instant.parse("2026-12-10T22:50:00Z"), false,
        listOf(FoundFile("Бюджет.pdf", "application/pdf"), FoundFile("photo.png", "image/png")))

    @Test fun loadedProtectedHistoryExcludesDeletedAndUnrelatedMessages() {
        val message = Message(MessageId("valid"), ConversationId("group"), UserId("peer"), ClientOpId("client"),
            1, MessageType.TEXT, "Встреча в пятницу", deliveryStatus = MessageDeliveryStatus.SENT,
            syncStatus = SyncStatus.SYNCED, createdAt = Instant.EPOCH)
        val state = ConversationUiState(
            conversationId = "group",
            conversation = Conversation(ConversationId("group"), ConversationType.GROUP, "Команда",
                e2eeRequired = true, updatedAt = Instant.EPOCH),
            messages = listOf(message, message.copy(id = MessageId("gone"), deletedAt = Instant.EPOCH),
                message.copy(id = MessageId("elsewhere"), conversationId = ConversationId("another"))),
            memberNames = mapOf(UserId("peer") to "Маша"),
        )
        val result = state.findLoaded(FindSpec(query = "встреча", author = "маш"))
        assertTrue(result.local)
        assertNull(result.next)
        assertEquals(listOf("valid"), result.items.map { it.id })
    }

    @Test fun combinedFiltersAndLocalDay() {
        val spec = FindSpec("план", "ОЛЬ", FindKind.LINKS, LocalDate.of(2026, 12, 11))
        assertTrue(spec.matches(row, ZoneId.of("Europe/Moscow")))
        assertFalse(spec.matches(row, ZoneId.of("UTC")))
        assertFalse(spec.copy(author = "Друг").matches(row, ZoneId.of("Europe/Moscow")))
        assertTrue(spec.useTextIndex)
    }

    @Test fun mediaAndFileNamesDoNotCrossMatch() {
        val file = FindSpec("БЮДЖЕТ", kind = FindKind.FILES)
        assertTrue(file.matches(row))
        assertFalse(file.useTextIndex)
        assertFalse(file.copy(kind = FindKind.MEDIA).matches(row))
        assertFalse(file.copy(query = "photo").matches(row))
        assertTrue(FindSpec(kind = FindKind.MEDIA).matches(row))
        assertFalse(FindSpec(kind = FindKind.TEXT).matches(row))
        assertTrue(FindSpec(kind = FindKind.AUDIO).matches(row.copy(voice = true, files = emptyList())))
        assertEquals("abc.png", FoundFile("abc\u202e.png", "image/png").visibleName)
    }
}
