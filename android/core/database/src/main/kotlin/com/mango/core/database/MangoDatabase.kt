package com.mango.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.mango.core.database.dao.ConversationDao
import com.mango.core.database.dao.MessageDao
import com.mango.core.database.dao.NotificationDao
import com.mango.core.database.dao.OutboxDao
import com.mango.core.database.dao.TaskDao
import com.mango.core.database.dao.UserDao
import com.mango.core.database.entity.AttachmentEntity
import com.mango.core.database.entity.ChatFolderCache
import com.mango.core.database.entity.ConversationEntity
import com.mango.core.database.entity.ConversationMemberEntity
import com.mango.core.database.entity.MessageEntity
import com.mango.core.database.entity.MessageGapEntity
import com.mango.core.database.entity.MessageReactionEntity
import com.mango.core.database.entity.NotificationEntity
import com.mango.core.database.entity.OutboxOperationEntity
import com.mango.core.database.entity.SyncStateEntity
import com.mango.core.database.entity.TaskAssigneeEntity
import com.mango.core.database.entity.TaskCommentEntity
import com.mango.core.database.entity.TaskEntity
import com.mango.core.database.entity.TaskEventEntity
import com.mango.core.database.entity.UserEntity

/**
 * Локальная база данных — единственный источник истины для пользовательского интерфейса.
 *
 * `exportSchema = true` обязателен: без экспортированной схемы невозможно
 * написать тест миграции, а значит невозможно безопасно менять схему
 * в приложении, которое уже установлено у пользователей.
 *
 * Деструктивные миграции НЕ включаются: в offline-first приложении
 * локальная база может содержать неотправленные сообщения и задачи,
 * и их потеря при обновлении приложения недопустима.
 */
@Database(
    entities = [
        UserEntity::class,
        ConversationEntity::class,
        ChatFolderCache::class,
        ConversationMemberEntity::class,
        MessageEntity::class,
        MessageReactionEntity::class,
        MessageGapEntity::class,
        AttachmentEntity::class,
        TaskEntity::class,
        TaskAssigneeEntity::class,
        TaskCommentEntity::class,
        TaskEventEntity::class,
        NotificationEntity::class,
        OutboxOperationEntity::class,
        SyncStateEntity::class,
    ],
    version = MangoDatabase.VERSION,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class MangoDatabase : RoomDatabase() {

    abstract fun userDao(): UserDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun taskDao(): TaskDao
    abstract fun outboxDao(): OutboxDao
    abstract fun notificationDao(): NotificationDao
    abstract fun attachmentDao(): com.mango.core.database.dao.AttachmentDao

    companion object {
        const val VERSION = 7
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE chat_folder_cache (owner_id TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
            }
        }
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE attachments ADD COLUMN selection_order INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN return_later INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN history_origin TEXT")
            }
        }
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN e2ee_required INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN is_favourite INTEGER NOT NULL DEFAULT 0")
            }
        }
        const val NAME = "mango.db"
    }
}
