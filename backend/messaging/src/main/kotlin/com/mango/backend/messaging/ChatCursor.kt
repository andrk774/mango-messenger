package com.mango.backend.messaging

import com.mango.backend.common.AppException
import java.time.Instant
import java.util.UUID

/** Stable list boundary, distinct from the event cursor. Keep PostgreSQL subsecond precision. */
internal data class ChatCursor(val pinned: Boolean, val activity: Instant, val id: UUID) {
    companion object {
        private val format = Regex("([01])_([0-9]{1,12})_([0-9]{1,9})_([0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12})")

        fun after(chat: ConversationDto): String {
            val activity = chat.lastMessage?.createdAt ?: chat.updatedAt
            return "${if (chat.isPinned) 1 else 0}_${activity.epochSecond}_${activity.nano}_${chat.id}"
        }

        fun parse(value: String): ChatCursor {
            val (pin, seconds, nanos, id) = format.matchEntire(value)?.destructured
                ?: throw AppException.BadRequest("Некорректный курсор списка чатов")
            return ChatCursor(pin == "1", Instant.ofEpochSecond(seconds.toLong(), nanos.toLong()), UUID.fromString(id))
        }
    }
}
