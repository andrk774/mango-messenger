package com.mango.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mango.core.database.entity.NotificationEntity
import com.mango.core.database.entity.UserEntity
import com.mango.core.model.PresenceStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface UserDao {

    @Upsert
    suspend fun upsertRaw(user: UserEntity)

    /**
     * Запись пользователя с сохранением отметки «это я».
     *
     * Сведения о людях приходят отовсюду: участники чата, исполнители
     * задач, авторы сообщений, результаты поиска — и все они записываются
     * с `isMe = false`. Если среди них оказывается сам пользователь,
     * прямая запись сбрасывала бы отметку, и приложение переставало бы
     * понимать, кто вошёл: отправка отказывала бы с «не авторизован».
     * Снять отметку может только выход из учётной записи (очистка базы).
     */
    @Transaction
    suspend fun upsert(user: UserEntity) {
        val wasMe = findById(user.id)?.isMe == true
        upsertRaw(if (wasMe && !user.isMe) user.copy(isMe = true) else user)
    }

    @Transaction
    suspend fun upsertAll(users: List<UserEntity>) {
        users.forEach { upsert(it) }
    }

    @Query("SELECT * FROM users WHERE id = :id")
    suspend fun findById(id: String): UserEntity?

    @Query("SELECT * FROM users WHERE id = :id")
    fun observeById(id: String): Flow<UserEntity?>

    @Query("SELECT * FROM users WHERE is_me = 1 LIMIT 1")
    fun observeCurrentUser(): Flow<UserEntity?>

    @Query("SELECT * FROM users WHERE is_me = 1 LIMIT 1")
    suspend fun currentUser(): UserEntity?

    @Query("SELECT id FROM users WHERE is_me = 1 LIMIT 1")
    suspend fun currentUserId(): String?

    @Query("SELECT * FROM users WHERE id IN (:ids)")
    suspend fun findByIds(ids: List<String>): List<UserEntity>

    @Query(
        """
        SELECT * FROM users
        WHERE is_me = 0
          AND (display_name LIKE '%' || :query || '%' OR username LIKE '%' || :query || '%')
        ORDER BY display_name
        LIMIT :limit
        """,
    )
    fun observeSearch(query: String, limit: Int = 50): Flow<List<UserEntity>>

    @Query("SELECT * FROM users WHERE is_me = 0 ORDER BY display_name")
    fun observeContacts(): Flow<List<UserEntity>>

    @Query("UPDATE users SET presence = :presence, last_seen_at = :lastSeenAt WHERE id = :id")
    suspend fun updatePresence(id: String, presence: PresenceStatus, lastSeenAt: Long?)

    /** Сброс признака текущего пользователя — при смене аккаунта. */
    @Query("UPDATE users SET is_me = 0 WHERE is_me = 1")
    suspend fun clearCurrentUserFlag()
}

@Dao
interface NotificationDao {
    // Filter before LIMIT. Exclude entries for removed content and conversations we left.
    @Query("""
        SELECT n.* FROM notifications n WHERE n.user_id=:owner
          AND (n.message_id IS NULL OR EXISTS (
            SELECT 1 FROM messages m JOIN conversations c ON c.id=m.conversation_id
            WHERE m.id=n.message_id AND c.id=n.conversation_id AND c.left_at IS NULL
              AND m.deleted_at IS NULL AND (c.muted_until IS NULL OR c.muted_until<=n.created_at)
          ))
          AND (n.task_id IS NULL OR EXISTS (
            SELECT 1 FROM tasks t WHERE t.id=n.task_id AND t.deleted_at IS NULL AND
              (t.created_by=:owner OR EXISTS (
                SELECT 1 FROM task_assignees a WHERE a.task_id=t.id AND a.user_id=:owner AND
                  (a.removed_at IS NULL OR a.assigned_at>a.removed_at)
              ))
          ))
        ORDER BY n.created_at DESC, n.id DESC LIMIT :limit
    """)
    fun observeInbox(owner: String, limit: Int = 200): Flow<List<NotificationEntity>>

    @Query("UPDATE notifications SET read_at=:now WHERE user_id=:owner AND id IN (:ids) AND read_at IS NULL")
    suspend fun readEntries(owner: String, ids: List<String>, now: Long)

    @Query("UPDATE notifications SET read_at=:now WHERE user_id=:owner AND read_at IS NULL")
    suspend fun readInbox(owner: String, now: Long)

    @Query("DELETE FROM notifications WHERE user_id=:owner AND read_at IS NOT NULL")
    suspend fun clearReadInbox(owner: String)

    @Query("DELETE FROM notifications WHERE user_id=:owner AND id=:id")
    suspend fun removeFromInbox(owner: String, id: String)

    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(notification: NotificationEntity): Long

    @Upsert
    suspend fun upsert(notification: NotificationEntity)

    @Upsert
    suspend fun upsertAll(notifications: List<NotificationEntity>)

    @Query("SELECT * FROM notifications ORDER BY created_at DESC LIMIT :limit")
    fun observeAll(limit: Int = 200): Flow<List<NotificationEntity>>

    @Query("SELECT COUNT(*) FROM notifications WHERE read_at IS NULL")
    fun observeUnreadCount(): Flow<Int>

    @Query("UPDATE notifications SET read_at = :readAt WHERE id IN (:ids) AND read_at IS NULL")
    suspend fun markRead(ids: List<String>, readAt: Long)

    @Query("UPDATE notifications SET read_at = :readAt WHERE read_at IS NULL")
    suspend fun markAllRead(readAt: Long)

    @Query("DELETE FROM notifications WHERE created_at < :beforeMillis")
    suspend fun deleteOlderThan(beforeMillis: Long)
}
