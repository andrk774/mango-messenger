package com.mango.messenger.ui.chats

import com.mango.core.model.*
import com.mango.core.network.dto.ChatFolderDto
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ChatFilterTest {
    private val direct = Conversation(ConversationId("d"), ConversationType.DIRECT, "Чат", updatedAt = Instant.EPOCH)

    @Test fun pinsSortStablyAndArchiveIsOnlySearchedInAll() {
        val archived = direct.copy(id = ConversationId("a"), isArchived = true, unreadCount = 2,
            isFavourite = true, returnLater = true)
        val group = direct.copy(id = ConversationId("g"), type = ConversationType.GROUP, isPinned = true)
        val pin = direct.copy(id = ConversationId("p"), isPinned = true)
        val chats = listOf(direct, archived, group, pin)
        assertEquals(listOf(group, pin, direct), chats.matchingFilter(ChatFilter.ALL))
        assertEquals(listOf(group, pin, direct, archived), chats.matchingFilter(ChatFilter.ALL, searching = true))
        assertEquals(listOf(pin, direct), chats.matchingFilter(ChatFilter.DIRECT))
        assertEquals(listOf(archived), chats.matchingFilter(ChatFilter.ARCHIVE))
        ChatFilter.entries.filterNot { it == ChatFilter.ARCHIVE || it == ChatFilter.ALL }.forEach {
            assertFalse(archived in chats.matchingFilter(it, searching = true))
        }
    }

    @Test fun folderMembershipPreservesOtherOverridesAndVersion() {
        val manual = ChatFolderDto("folder", "Тест", "manual", 4, include = setOf("elsewhere"))
        assertFalse(manual.containsChat(direct))
        assertTrue(manual.toggle(direct).containsChat(direct))
        assertEquals(manual, manual.toggle(direct).toggle(direct))
        val folder = manual.copy(rule = "direct", exclude = setOf("other"))
        val excluded = folder.toggle(direct)
        assertTrue(folder.containsChat(direct))
        assertFalse(excluded.containsChat(direct))
        assertEquals(setOf("d", "other"), excluded.exclude)
        val restored = excluded.toggle(direct)
        assertTrue(restored.containsChat(direct))
        assertEquals(setOf("d", "elsewhere"), restored.include)
        assertEquals(setOf("other"), restored.exclude)
        assertEquals(4, restored.version)
        assertTrue(manual.copy(rule = "groups").containsChat(direct.copy(type = ConversationType.GROUP)))
        assertTrue(manual.copy(rule = "unread").containsChat(direct.copy(unreadCount = 2)))
        assertTrue(manual.copy(rule = "favourites").containsChat(direct.copy(isFavourite = true)))
    }

    @Test fun folderNamesMatchServerRules() {
        assertFalse(validFolderName("   "))
        assertFalse(validFolderName("x".repeat(41)))
        assertFalse(validFolderName("a\nb"))
        assertFalse(validFolderName("abc\u202e"))
        assertTrue(validFolderName("Работа"))
        assertTrue(validFolderName("x".repeat(40)))
    }

    @Test fun personalReminderDoesNotAffectUnreadOrFavourites() {
        val seen = Conversation(ConversationId("seen"), ConversationType.DIRECT, "Seen",
            lastReadSeq = 5, lastEventSeq = 5, returnLater = true, updatedAt = Instant.EPOCH)
        val pending = seen.copy(id = ConversationId("pending"), lastEventSeq = 6, unreadCount = 1)
        val favourite = pending.copy(id = ConversationId("fav"), returnLater = false, isFavourite = true)
        val chats = listOf(seen, pending, favourite)
        assertEquals(listOf(seen, pending), chats.matchingFilter(ChatFilter.RETURN_LATER))
        assertEquals(listOf(pending, favourite), chats.matchingFilter(ChatFilter.UNREAD))
        assertEquals(listOf(favourite), chats.matchingFilter(ChatFilter.FAVOURITES))
        assertFalse(seen.hasUnread)
    }

    @Test fun filtersUseMembershipStateAndConversationType() {
        val direct = Conversation(ConversationId("direct"), ConversationType.DIRECT, "Direct", updatedAt = Instant.EPOCH)
        val unread = direct.copy(id = ConversationId("unread"), unreadCount = 3)
        val favourite = direct.copy(id = ConversationId("favourite"), isFavourite = true)
        val group = direct.copy(id = ConversationId("group"), type = ConversationType.GROUP)
        val all = listOf(direct, unread, favourite, group)
        assertEquals(all, all.matchingFilter(ChatFilter.ALL))
        assertEquals(listOf(unread), all.matchingFilter(ChatFilter.UNREAD))
        assertEquals(listOf(favourite), all.matchingFilter(ChatFilter.FAVOURITES))
        assertEquals(listOf(group), all.matchingFilter(ChatFilter.GROUPS))
        assertTrue(listOf(direct).matchingFilter(ChatFilter.FAVOURITES).isEmpty())
    }
}
