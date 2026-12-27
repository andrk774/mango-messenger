package com.mango.messenger.ui.chats

import com.mango.core.model.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ChatFilterTest {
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
