package com.mango.backend.messaging

import com.mango.backend.common.ApiJson
import com.mango.backend.common.hasE2eeSchema
import com.mango.backend.common.instant
import com.mango.backend.common.intOrNull
import com.mango.backend.common.instantOrNull
import com.mango.backend.common.longOrNull
import com.mango.backend.common.query
import com.mango.backend.common.queryOne
import com.mango.backend.common.update
import com.mango.backend.common.uuid
import com.mango.backend.common.uuidOrNull
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

data class MembershipRecord(
    val role: String,
    val lastReadSeq: Long,
    val joinedAt: Instant,
) {
    val canManageMembers: Boolean get() = role == "OWNER" || role == "ADMIN"
}

/**
 * Доступ к данным чатов и сообщений.
 *
 * Каждый запрос, читающий чужие данные, содержит условие принадлежности
 * к чату. Защита от доступа по подобранному идентификатору строится
 * именно на этом, а не на непредсказуемости UUID.
 */
class MessagingRepository {

    private fun conversationSelect(connection: Connection): String =
        if (connection.hasE2eeSchema()) CONVERSATION_SELECT else CONVERSATION_SELECT.replace(
            "EXISTS(SELECT 1 FROM e2ee_groups eg WHERE eg.conversation_id=c.id)", "FALSE")

    fun requireLegacyWritesAllowed(connection: Connection, conversationId: UUID) {
        if (!connection.hasE2eeSchema()) return
        if (connection.queryOne("SELECT conversation_id FROM e2ee_groups WHERE conversation_id=?", conversationId) { it.uuid("conversation_id") } != null)
            throw com.mango.backend.common.AppException.Conflict("Для этого чата требуется сквозное шифрование; обновите приложение")
    }

    // ─────────────────────────── участие ───────────────────────────

    /**
     * Проверка принадлежности к чату.
     *
     * Вызывается перед КАЖДОЙ операцией с сообщениями. Возвращает `null`,
     * если пользователь не состоит в чате или вышел из него.
     */
    fun membership(connection: Connection, conversationId: UUID, userId: UUID): MembershipRecord? =
        connection.queryOne(
            """
            SELECT role, last_read_seq, joined_at
            FROM conversation_members
            WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
            """.trimIndent(),
            conversationId, userId,
        ) { rs ->
            MembershipRecord(
                role = rs.getString("role"),
                lastReadSeq = rs.getLong("last_read_seq"),
                joinedAt = rs.instant("joined_at"),
            )
        }

    /** Идентификаторы активных участников — получатели событий. */
    fun memberIds(connection: Connection, conversationId: UUID): List<UUID> =
        connection.query(
            """
            SELECT user_id FROM conversation_members
            WHERE conversation_id = ? AND left_at IS NULL
            """.trimIndent(),
            conversationId,
        ) { it.uuid("user_id") }

    fun members(connection: Connection, conversationId: UUID): List<MemberDto> =
        connection.query(
            """
            SELECT cm.user_id, cm.role, cm.joined_at, cm.last_read_seq,
                   u.username, u.display_name, u.avatar_url
            FROM conversation_members cm
            JOIN users u ON u.id = cm.user_id
            WHERE cm.conversation_id = ? AND cm.left_at IS NULL
            ORDER BY
                CASE cm.role WHEN 'OWNER' THEN 0 WHEN 'ADMIN' THEN 1 ELSE 2 END,
                u.display_name
            """.trimIndent(),
            conversationId,
        ) { rs ->
            MemberDto(
                userId = rs.uuid("user_id"),
                username = rs.getString("username"),
                displayName = rs.getString("display_name"),
                avatarUrl = rs.getString("avatar_url"),
                role = rs.getString("role"),
                joinedAt = rs.instant("joined_at"),
                lastReadSeq = rs.getLong("last_read_seq"),
            )
        }

    fun usersExist(connection: Connection, ids: Collection<UUID>): Set<UUID> {
        if (ids.isEmpty()) return emptySet()
        val placeholders = ids.joinToString(", ") { "?" }
        return connection.query(
            "SELECT id FROM users WHERE deleted_at IS NULL AND id IN ($placeholders)",
            *ids.toTypedArray(),
        ) { it.uuid("id") }.toSet()
    }

    // ─────────────────────────── чаты ───────────────────────────

    /**
     * Создание чата.
     *
     * Для DIRECT используется `ON CONFLICT DO NOTHING`: повторная попытка
     * открыть переписку с тем же человеком не должна создавать второй чат,
     * а конфликт здесь — штатный исход, а не ошибка (исключение прервало бы
     * транзакцию).
     */
    fun insertConversation(
        connection: Connection,
        id: UUID,
        type: String,
        title: String?,
        createdBy: UUID,
        directKey: String?,
        now: Instant,
    ): UUID? = connection.queryOne(
        """
        INSERT INTO conversations (id, type, title, created_by, direct_key, created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (direct_key) WHERE type = 'DIRECT' AND deleted_at IS NULL DO NOTHING
        RETURNING id
        """.trimIndent(),
        id, type, title, createdBy, directKey, now, now,
    ) { it.uuid("id") }

    fun findByDirectKey(connection: Connection, directKey: String): UUID? =
        connection.queryOne(
            """
            SELECT id FROM conversations
            WHERE direct_key = ? AND type = 'DIRECT' AND deleted_at IS NULL
            """.trimIndent(),
            directKey,
        ) { it.uuid("id") }

    fun insertMember(
        connection: Connection,
        conversationId: UUID,
        userId: UUID,
        role: String,
        now: Instant,
    ) = connection.update(
        """
        INSERT INTO conversation_members (conversation_id, user_id, role, joined_at)
        VALUES (?, ?, ?, ?)
        ON CONFLICT (conversation_id, user_id)
        DO UPDATE SET
            -- Повторное добавление действующего участника ничего не меняет:
            -- иначе оно молча понизило бы администратора до участника.
            role      = CASE WHEN conversation_members.left_at IS NULL
                             THEN conversation_members.role ELSE EXCLUDED.role END,
            joined_at = CASE WHEN conversation_members.left_at IS NULL
                             THEN conversation_members.joined_at ELSE EXCLUDED.joined_at END,
            left_at   = NULL
        """.trimIndent(),
        conversationId, userId, role, now,
    )

    fun conversationsFor(
        connection: Connection, userId: UUID, limit: Int, cursor: String? = null,
    ): List<ConversationDto> {
        val base = conversationSelect(connection) + " WHERE cm.user_id = ? AND cm.left_at IS NULL"
        val order = " ORDER BY cm.is_pinned DESC, COALESCE(m.created_at, c.updated_at) DESC, c.id DESC LIMIT ?"
        if (cursor == null) return connection.query(base + order, userId, limit, map = ::mapConversation)

        val key = ChatCursor.parse(cursor)
        return connection.query(
            base + " AND (cm.is_pinned, COALESCE(m.created_at, c.updated_at), c.id) < (?, ?, ?)" + order,
            userId, key.pinned, key.activity, key.id, limit, map = ::mapConversation,
        )
    }

    fun conversationFor(connection: Connection, userId: UUID, id: UUID): ConversationDto? =
        connection.queryOne(
            conversationSelect(connection) +
                " WHERE cm.user_id = ? AND cm.left_at IS NULL AND c.id = ?",
            userId, id,
        ) { mapConversation(it) }

    fun touchConversation(
        connection: Connection,
        conversationId: UUID,
        lastMessageId: UUID?,
        now: Instant,
    ) = connection.update(
        "UPDATE conversations SET last_message_id = ?, updated_at = ? WHERE id = ?",
        lastMessageId, now, conversationId,
    )

    // ─────────────────────── управление группой ───────────────────────

    /**
     * Блокировка чата для изменения состава.
     *
     * Та же строка, что сериализует выдачу номеров сообщений. Два
     * одновременных добавления участников иначе оба увидели бы, что
     * место в группе есть, и вместе превысили бы предел.
     */
    fun lockConversationForChange(connection: Connection, conversationId: UUID): String? =
        connection.queryOne(
            "SELECT type FROM conversations WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
            conversationId,
        ) { it.getString("type") }

    fun activeMemberCount(connection: Connection, conversationId: UUID): Int =
        connection.queryOne(
            "SELECT count(*) AS n FROM conversation_members WHERE conversation_id = ? AND left_at IS NULL",
            conversationId,
        ) { it.getInt("n") } ?: 0

    fun markLeft(connection: Connection, conversationId: UUID, userId: UUID, now: Instant): Int =
        connection.update(
            """
            UPDATE conversation_members SET left_at = ?
            WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
            """.trimIndent(),
            now, conversationId, userId,
        )

    fun setRole(connection: Connection, conversationId: UUID, userId: UUID, role: String): Int =
        connection.update(
            """
            UPDATE conversation_members SET role = ?
            WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
            """.trimIndent(),
            role, conversationId, userId,
        )

    /**
     * Кому перейдёт владение, если владелец уходит.
     *
     * Сначала самый давний администратор, затем самый давний участник:
     * группа без владельца не может ни добавить людей, ни назначить
     * администраторов, и осталась бы такой навсегда.
     */
    fun successorFor(connection: Connection, conversationId: UUID, leaving: UUID): UUID? =
        connection.queryOne(
            """
            SELECT user_id FROM conversation_members
            WHERE conversation_id = ? AND user_id <> ? AND left_at IS NULL
            ORDER BY CASE role WHEN 'ADMIN' THEN 0 ELSE 1 END, joined_at, user_id
            LIMIT 1
            """.trimIndent(),
            conversationId, leaving,
        ) { it.uuid("user_id") }

    fun updateTitle(connection: Connection, conversationId: UUID, title: String, now: Instant): Int =
        connection.update(
            "UPDATE conversations SET title = ?, updated_at = ? WHERE id = ? AND deleted_at IS NULL",
            title, now, conversationId,
        )

    fun softDeleteConversation(connection: Connection, conversationId: UUID, now: Instant): Int =
        connection.update(
            "UPDATE conversations SET deleted_at = ?, updated_at = ? WHERE id = ? AND deleted_at IS NULL",
            now, now, conversationId,
        )

    fun member(connection: Connection, conversationId: UUID, userId: UUID): MemberDto? =
        members(connection, conversationId).firstOrNull { it.userId == userId }

    fun displayNames(connection: Connection, ids: Collection<UUID>): Map<UUID, String> {
        if (ids.isEmpty()) return emptyMap()
        val placeholders = ids.joinToString(",") { "?" }
        return connection.query(
            "SELECT id, display_name FROM users WHERE id IN ($placeholders)",
            *ids.toTypedArray(),
        ) { it.uuid("id") to it.getString("display_name") }.toMap()
    }

    // ───────────────────────── вложения ─────────────────────────

    /**
     * Привязка загруженных вложений к сообщению.
     *
     * Одним UPDATE с условиями, которые и составляют проверку прав:
     * вложение загрузил отправитель, для этого же чата, файл прошёл
     * проверку и ещё ни к чему не привязан. Возвращает привязанные
     * идентификаторы — вызывающий сравнивает их с запрошенными.
     */
    fun claimAttachments(
        connection: Connection,
        attachmentIds: List<UUID>,
        ownerId: UUID,
        conversationId: UUID,
        messageId: UUID,
    ): Set<UUID> {
        if (attachmentIds.isEmpty()) return emptySet()
        val placeholders = attachmentIds.joinToString(",") { "?" }
        return connection.query(
            """
            UPDATE attachments SET message_id = ?
            WHERE id IN ($placeholders)
              AND owner_id = ? AND conversation_id = ?
              AND scan_status = 'CLEAN' AND message_id IS NULL AND deleted_at IS NULL
            RETURNING id
            """.trimIndent(),
            messageId, *attachmentIds.toTypedArray(), ownerId, conversationId,
        ) { it.uuid("id") }.toSet()
    }

    /** Вложения пачки сообщений одним запросом, в порядке загрузки. */
    fun attachmentsOf(connection: Connection, messageIds: Collection<UUID>): Map<UUID, List<AttachmentDto>> {
        if (messageIds.isEmpty()) return emptyMap()
        val placeholders = messageIds.joinToString(",") { "?" }
        return connection.query(
            """
            SELECT id, message_id, mime_type, size_bytes, file_name, width, height, duration_ms
            FROM attachments
            WHERE message_id IN ($placeholders) AND deleted_at IS NULL
            ORDER BY created_at, id
            """.trimIndent(),
            *messageIds.toTypedArray(),
        ) { rs ->
            rs.uuid("message_id") to AttachmentDto(
                id = rs.uuid("id"),
                mimeType = rs.getString("mime_type"),
                sizeBytes = rs.getLong("size_bytes"),
                fileName = rs.getString("file_name"),
                width = rs.intOrNull("width"),
                height = rs.intOrNull("height"),
                durationMs = rs.intOrNull("duration_ms"),
            )
        }.groupBy({ it.first }, { it.second })
    }

    /** Дополняет сообщения их вложениями. Удалённым вложения не отдаются. */
    fun withAttachments(connection: Connection, messages: List<MessageDto>): List<MessageDto> {
        val ids = messages
            .filter { it.deletedAt == null && it.type != "TEXT" && it.type != "SYSTEM" }
            .map { it.id }
        if (messages.isEmpty()) return messages
        val byMessage = attachmentsOf(connection, ids)
        val messageIds = messages.filter { it.deletedAt == null }.map { it.id }
        val reactions = if (messageIds.isEmpty()) emptyMap() else connection.query(
            "SELECT message_id, user_id, emoji, created_at FROM message_reactions WHERE message_id IN (${messageIds.joinToString { "?" }}) ORDER BY created_at, user_id, emoji",
            *messageIds.toTypedArray(),
        ) { rs -> rs.uuid("message_id") to ReactionDto(rs.uuid("user_id"), rs.getString("emoji"), rs.getTimestamp("created_at").toInstant()) }
            .groupBy({ it.first }, { it.second })
        return messages.map { message ->
            message.copy(attachments = byMessage[message.id].orEmpty(), reactions = reactions[message.id].orEmpty())
        }
    }

    fun setReaction(connection: Connection, messageId: UUID, userId: UUID, emoji: String, add: Boolean, now: Instant) {
        if (add) connection.update("INSERT INTO message_reactions(message_id,user_id,emoji,created_at) VALUES (?,?,?,?) ON CONFLICT DO NOTHING", messageId,userId,emoji,now)
        else connection.update("DELETE FROM message_reactions WHERE message_id=? AND user_id=? AND emoji=?",messageId,userId,emoji)
    }

    // ───────────────────────── сообщения ─────────────────────────

    /**
     * Блокировка чата на время выдачи порядкового номера.
     *
     * `SELECT ... FOR UPDATE` сериализует одновременные отправки в один чат.
     * Это обязательное условие корректности: без блокировки два запроса
     * могли бы получить одинаковый `seq`, а уникальный индекс превратил бы
     * это в отказ вместо упорядочивания.
     *
     * Блокировка берётся ДО проверки на дубликат, поэтому повторная
     * доставка одной и той же операции увидит уже зафиксированное
     * сообщение и не создаст второе.
     */
    fun lockConversation(connection: Connection, conversationId: UUID): Boolean =
        connection.queryOne(
            "SELECT id FROM conversations WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
            conversationId,
        ) { true } ?: false

    fun findByClientMsgId(
        connection: Connection,
        conversationId: UUID,
        senderId: UUID,
        clientMsgId: String,
    ): MessageDto? = connection.queryOne(
        "$MESSAGE_SELECT WHERE m.conversation_id = ? AND m.sender_id = ? AND m.client_msg_id = ?",
        conversationId, senderId, clientMsgId,
    ) { mapMessage(it) }?.let { withAttachments(connection, listOf(it)).single() }

    /**
     * Выдаёт следующий порядковый номер.
     *
     * Счётчик живёт в строке чата, поэтому инкремент атомарен и защищён
     * той же блокировкой, что взята в [lockConversation].
     */
    fun nextSeq(connection: Connection, conversationId: UUID): Long =
        connection.queryOne(
            """
            UPDATE conversations SET last_event_seq = last_event_seq + 1
            WHERE id = ?
            RETURNING last_event_seq
            """.trimIndent(),
            conversationId,
        ) { it.getLong("last_event_seq") }
            ?: error("Чат $conversationId исчез между блокировкой и выдачей номера")

    fun insertMessage(
        connection: Connection,
        id: UUID,
        conversationId: UUID,
        senderId: UUID,
        clientMsgId: String,
        seq: Long,
        type: String,
        body: String?,
        replyToId: UUID?,
        now: Instant,
    ) = connection.update(
        """
        INSERT INTO messages
            (id, conversation_id, sender_id, client_msg_id, seq, type, body, reply_to_id, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent(),
        id, conversationId, senderId, clientMsgId, seq, type, body, replyToId, now,
    )

    fun messageById(connection: Connection, id: UUID): MessageDto? =
        connection.queryOne("$MESSAGE_SELECT WHERE m.id = ?", id) { mapMessage(it) }
            ?.let { withAttachments(connection, listOf(it)).single() }

    /**
     * Страница истории.
     *
     * Пагинация по `seq`, без OFFSET: смещение заставляет базу
     * пересчитывать пропускаемые строки, и чем глубже уходит прокрутка,
     * тем дороже становится запрос.
     */
    fun history(
        connection: Connection,
        conversationId: UUID,
        beforeSeq: Long?,
        afterSeq: Long?,
        limit: Int,
    ): List<MessageDto> =
        withAttachments(connection, historyPage(connection, conversationId, beforeSeq, afterSeq, limit))

    fun searchMessages(connection: Connection, conversationId: UUID, query: String, beforeSeq: Long?, limit: Int): List<MessageDto> =
        withAttachments(connection, connection.query(
            "$MESSAGE_SELECT WHERE m.conversation_id = ? AND m.deleted_at IS NULL " +
                "AND strpos(lower(COALESCE(m.body, '')), lower(?)) > 0 " +
                "AND m.seq < ? ORDER BY m.seq DESC LIMIT ?",
            conversationId, query, beforeSeq ?: Long.MAX_VALUE, limit,
        ) { mapMessage(it) })

    private fun historyPage(
        connection: Connection,
        conversationId: UUID,
        beforeSeq: Long?,
        afterSeq: Long?,
        limit: Int,
    ): List<MessageDto> = when {
        // Догрузка вперёд — заполнение разрыва в истории клиента.
        afterSeq != null -> connection.query(
            "$MESSAGE_SELECT WHERE m.conversation_id = ? AND m.seq > ? ORDER BY m.seq ASC LIMIT ?",
            conversationId, afterSeq, limit,
        ) { mapMessage(it) }

        // Обычная прокрутка назад.
        beforeSeq != null -> connection.query(
            "$MESSAGE_SELECT WHERE m.conversation_id = ? AND m.seq < ? ORDER BY m.seq DESC LIMIT ?",
            conversationId, beforeSeq, limit,
        ) { mapMessage(it) }

        else -> connection.query(
            "$MESSAGE_SELECT WHERE m.conversation_id = ? ORDER BY m.seq DESC LIMIT ?",
            conversationId, limit,
        ) { mapMessage(it) }
    }

    fun editMessage(connection: Connection, id: UUID, body: String, now: Instant): Int =
        connection.update(
            "UPDATE messages SET body = ?, edited_at = ? WHERE id = ? AND deleted_at IS NULL",
            body, now, id,
        )

    /**
     * Удаление сообщения.
     *
     * Строка сохраняется: на неё могут ссылаться ответы и задачи,
     * а порядковый номер обязан остаться занятым, иначе в нумерации
     * появится дыра и клиент будет считать, что пропустил сообщение.
     */
    fun deleteMessage(connection: Connection, id: UUID, now: Instant): Int =
        connection.update(
            "UPDATE messages SET deleted_at = ?, body = NULL WHERE id = ? AND deleted_at IS NULL",
            now, id,
        )

    // ──────────────────── отметка о прочтении ────────────────────

    /**
     * Продвижение отметки о прочтении.
     *
     * Значение только растёт: запоздавший запрос с меньшим номером
     * не должен «откатывать» прочитанное назад.
     */
    fun advanceReadMarker(
        connection: Connection,
        conversationId: UUID,
        userId: UUID,
        seq: Long,
    ): Long = connection.queryOne(
        """
        UPDATE conversation_members
        SET last_read_seq = GREATEST(last_read_seq, ?)
        WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
        RETURNING last_read_seq
        """.trimIndent(),
        seq, conversationId, userId,
    ) { it.getLong("last_read_seq") } ?: 0L

    // ───────────────────────── пользователи ─────────────────────────

    fun searchUsers(
        connection: Connection,
        query: String,
        excludeUserId: UUID,
        limit: Int,
    ): List<UserSummaryDto> = connection.query(
        """
        SELECT id, username, display_name, avatar_url
        FROM users
        WHERE deleted_at IS NULL
          AND id <> ?
          AND (username ILIKE ? OR display_name ILIKE ?)
        ORDER BY display_name
        LIMIT ?
        """.trimIndent(),
        excludeUserId, "%$query%", "%$query%", limit,
    ) { rs ->
        UserSummaryDto(
            id = rs.uuid("id"),
            username = rs.getString("username"),
            displayName = rs.getString("display_name"),
            avatarUrl = rs.getString("avatar_url"),
        )
    }

    // ──────────────────────── отображение ────────────────────────

    private fun mapMessage(rs: ResultSet): MessageDto {
        val replyToId = rs.uuidOrNull("reply_to_id")
        return MessageDto(
            id = rs.uuid("id"),
            conversationId = rs.uuid("conversation_id"),
            senderId = rs.uuid("sender_id"),
            senderName = rs.getString("sender_name") ?: "",
            clientMsgId = rs.getString("client_msg_id"),
            seq = rs.getLong("seq"),
            type = rs.getString("type"),
            body = rs.getString("body").takeUnless { rs.getString("type") == "SYSTEM" },
            system = systemEventOf(rs.getString("type"), rs.getString("body")),
            replyTo = replyToId?.let {
                val snapshot = rs.getString("reply_body")
                val replyDeleted = rs.instantOrNull("reply_deleted_at") != null
                MessageReferenceDto(
                    messageId = it,
                    senderName = rs.getString("reply_sender_name") ?: "",
                    textSnapshot = snapshot,
                    // Исходное сообщение удалено или недоступно: переход
                    // к нему блокируется, но сам ответ остаётся читаемым.
                    isUnavailable = replyDeleted || snapshot == null,
                )
            },
            editedAt = rs.instantOrNull("edited_at"),
            deletedAt = rs.instantOrNull("deleted_at"),
            pinnedAt = rs.instantOrNull("pinned_at"),
            expiresAt = rs.instantOrNull("expires_at"),
            createdAt = rs.instant("created_at"),
        )
    }

    /**
     * Системное сообщение хранит в `body` структуру события.
     * Нераспознанное содержимое не роняет выдачу истории: сообщение
     * отдаётся без структуры, и клиент покажет его как служебное.
     */
    private fun systemEventOf(type: String, body: String?): SystemEventDto? {
        if (type != "SYSTEM" || body == null) return null
        return runCatching { ApiJson.decodeFromString(SystemEventDto.serializer(), body) }.getOrNull()
    }

    private fun mapConversation(rs: ResultSet): ConversationDto {
        val type = rs.getString("type")
        val storedTitle = rs.getString("title")
        val counterpartName = rs.getString("other_name")

        val messageId = rs.uuidOrNull("msg_id")
        val lastMessage = messageId?.let {
            MessageDto(
                id = it,
                conversationId = rs.uuid("id"),
                senderId = rs.uuid("msg_sender_id"),
                senderName = rs.getString("msg_sender_name") ?: "",
                clientMsgId = rs.getString("msg_client_msg_id"),
                seq = rs.getLong("msg_seq"),
                type = rs.getString("msg_type"),
                body = rs.getString("msg_body").takeUnless { rs.getString("msg_type") == "SYSTEM" },
                system = systemEventOf(rs.getString("msg_type"), rs.getString("msg_body")),
                replyTo = null,
                editedAt = rs.instantOrNull("msg_edited_at"),
                deletedAt = rs.instantOrNull("msg_deleted_at"),
                pinnedAt = rs.instantOrNull("msg_pinned_at"),
                createdAt = rs.instant("msg_created_at"),
            )
        }

        return ConversationDto(
            id = rs.uuid("id"),
            type = type,
            // У личного чата нет собственного названия: показывается имя
            // собеседника. Подстановка выполняется на сервере, чтобы
            // клиенты не повторяли одну и ту же логику каждый свою.
            title = when {
                type == "DIRECT" -> counterpartName ?: "Личный чат"
                else -> storedTitle ?: "Без названия"
            },
            avatarUrl = if (type == "DIRECT") rs.getString("other_avatar") else rs.getString("avatar_url"),
            memberCount = rs.getInt("member_count"),
            myRole = rs.getString("my_role"),
            isFavourite = rs.getBoolean("is_favourite"),
            returnLater = rs.getBoolean("return_later"),
            isPinned = rs.getBoolean("is_pinned"),
            isArchived = rs.getBoolean("is_archived"),
            e2eeRequired = rs.getBoolean("e2ee_required"),
            lastEventSeq = rs.getLong("last_event_seq"),
            lastReadSeq = rs.getLong("last_read_seq"),
            unreadCount = rs.getInt("unread_count"),
            mutedUntil = rs.instantOrNull("muted_until"),
            lastMessage = lastMessage,
            createdAt = rs.instant("created_at"),
            updatedAt = rs.instant("updated_at"),
        )
    }

    private companion object {

        /**
         * Выборка сообщения вместе с автором и снимком сообщения-ответа.
         *
         * Соединения выполняются в одном запросе: иначе список из полусотни
         * сообщений порождал бы сотню дополнительных обращений к базе.
         */
        const val MESSAGE_SELECT = """
            SELECT m.id, m.conversation_id, m.sender_id, m.client_msg_id, m.seq,
                   m.type, m.body, m.reply_to_id, m.edited_at, m.deleted_at,
                   m.pinned_at, m.created_at, m.expires_at,
                   sender.display_name AS sender_name,
                   reply.body         AS reply_body,
                   reply.deleted_at   AS reply_deleted_at,
                   reply_sender.display_name AS reply_sender_name
            FROM messages m
            JOIN users sender ON sender.id = m.sender_id
            LEFT JOIN messages reply ON reply.id = m.reply_to_id
            LEFT JOIN users reply_sender ON reply_sender.id = reply.sender_id
        """

        /**
         * Список чатов одним запросом.
         *
         * Последнее сообщение берётся через LATERAL: это один проход по
         * индексу `(conversation_id, seq DESC)` на каждый чат вместо
         * отдельного запроса из кода.
         */
        /**
         * Общая часть выборки чатов: условия WHERE и порядок дописываются
         * вызывающим. Склейка строк вместо подмены по образцу — чтобы
         * изменение одного запроса не ломало молча другой.
         *
         * Последнее сообщение берётся через LATERAL: это один проход по
         * индексу `(conversation_id, seq DESC)` на каждый чат вместо
         * отдельного запроса из кода.
         */
        const val CONVERSATION_SELECT = """
            SELECT
                c.id, c.type, c.title, c.avatar_url, c.last_event_seq,
                c.created_at, c.updated_at,
                EXISTS(SELECT 1 FROM e2ee_groups eg WHERE eg.conversation_id=c.id) AS e2ee_required,
                cm.role AS my_role, cm.last_read_seq, cm.muted_until, cm.is_favourite, cm.return_later,
                cm.is_pinned, cm.is_archived,
                (SELECT count(*) FROM conversation_members x
                  WHERE x.conversation_id = c.id AND x.left_at IS NULL) AS member_count,
                other.display_name AS other_name,
                other.avatar_url   AS other_avatar,
                m.id            AS msg_id,
                m.sender_id     AS msg_sender_id,
                m.client_msg_id AS msg_client_msg_id,
                m.seq           AS msg_seq,
                m.type          AS msg_type,
                m.body          AS msg_body,
                m.edited_at     AS msg_edited_at,
                m.deleted_at    AS msg_deleted_at,
                m.pinned_at     AS msg_pinned_at,
                m.created_at    AS msg_created_at,
                sender.display_name AS msg_sender_name,
                (SELECT count(*) FROM messages um
                  WHERE um.conversation_id = c.id
                    AND um.seq > cm.last_read_seq
                    AND um.deleted_at IS NULL
                    AND um.type <> 'SYSTEM'
                    AND um.sender_id <> cm.user_id) AS unread_count
            FROM conversation_members cm
            JOIN conversations c ON c.id = cm.conversation_id AND c.deleted_at IS NULL
            LEFT JOIN LATERAL (
                SELECT u.display_name, u.avatar_url
                FROM conversation_members ocm
                JOIN users u ON u.id = ocm.user_id
                WHERE ocm.conversation_id = c.id
                  AND ocm.user_id <> cm.user_id
                  AND ocm.left_at IS NULL
                LIMIT 1
            ) other ON c.type = 'DIRECT'
            LEFT JOIN LATERAL (
                SELECT * FROM messages
                WHERE conversation_id = c.id
                ORDER BY seq DESC
                LIMIT 1
            ) m ON TRUE
            LEFT JOIN users sender ON sender.id = m.sender_id
        """
    }
}
