package com.mango.messenger.ui.chats

import com.mango.core.model.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ChatFilterTest {
    @Test fun filtersUseMembershipStateAndConversationType() {
        val direct = Conversation(ConversationId("direct"), ConversationType.DIRECT, "Direct", updatedAt = Instant.EPOCH)
        val unread = direct.copy(id = ConversationId("unread"), unreadCount = 3)
        val favourite = direct.copy(id = ConversationId("favourite"), isFavourite = true)
        val group = direct.copy(id = ConversationId("group"), type = ConversationType.GROUP)
        val all = listOf(direct, unread, favourite, group)
        val archived = favourite.copy(isArchived = true, folder = "Работа")
        val folder = unread.copy(folder = "Работа")
        val assigned = all + archived + folder
        assertEquals(listOf(archived), assigned.matchingFilter(ChatFilter.ARCHIVE))
        assertEquals(listOf(folder), assigned.matchingFilter(ChatFilter.ALL, "Работа"))
        assertEquals(listOf(favourite), assigned.matchingFilter(ChatFilter.FAVOURITES))
        assertEquals(all, all.matchingFilter(ChatFilter.ALL))
        assertEquals(listOf(unread), all.matchingFilter(ChatFilter.UNREAD))
        assertEquals(listOf(favourite), all.matchingFilter(ChatFilter.FAVOURITES))
        assertEquals(listOf(group), all.matchingFilter(ChatFilter.GROUPS))
        assertTrue(listOf(direct).matchingFilter(ChatFilter.FAVOURITES).isEmpty())
    }
}
