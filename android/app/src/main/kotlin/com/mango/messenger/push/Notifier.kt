package com.mango.messenger.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.net.toUri
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.mango.core.database.MangoDatabase
import com.mango.core.datastore.SettingsStore
import com.mango.core.model.MessageType
import com.mango.messenger.MainActivity
import com.mango.messenger.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Показ уведомлений.
 *
 * Содержимое берётся из локальной базы, а не из push: провайдер получает
 * только идентификаторы (ADR-0010). Текст сообщения на экране блокировки —
 * только если пользователь явно включил это в настройках.
 */
@Singleton
class Notifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MangoDatabase,
    private val settingsStore: SettingsStore,
    private val sessionManager: com.mango.core.network.auth.SessionManager,
) {

    fun createChannels() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_MESSAGES, "Сообщения", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(CHANNEL_REMINDERS, "Напоминания о задачах", NotificationManager.IMPORTANCE_HIGH),
            ),
        )
    }

    suspend fun showMessage(conversationId: String, messageId: String) = withContext(Dispatchers.IO) {
        if (!sessionManager.restore()) return@withContext
        val owner = sessionManager.currentUserId() ?: return@withContext
        val settings = settingsStore.settings.first()
        if (!settings.messageNotificationsEnabled || !canPost()) return@withContext
        // Приложение открыто — сообщение и так видно, звук был бы лишним.
        if (isInForeground()) return@withContext

        val conversation = database.conversationDao().findById(conversationId) ?: return@withContext
        if (conversation.leftAt != null) return@withContext
        if ((conversation.mutedUntil ?: 0) > System.currentTimeMillis()) return@withContext

        val message = database.messageDao().findById(messageId)
        if (message != null && (message.conversationId != conversationId || message.deletedAt != null ||
                message.senderId == owner || message.type == MessageType.SYSTEM ||
                (message.seq ?: Long.MAX_VALUE) <= conversation.lastReadSeq)) return@withContext
        val sender = message?.let { database.userDao().findById(it.senderId) }
        val policy = com.mango.messenger.ChatNoticePolicy(
            conversation.e2eeRequired, settings.mirrorMessageNotifications, settings.showMessagePreviewInNotification,
        )
        val text = when {
            !policy.showText -> "Новое сообщение"
            message == null -> "Новое сообщение"
            !message.body.isNullOrBlank() && message.type != MessageType.SYSTEM -> message.body!!
            message.type == MessageType.IMAGE -> "Фотография"
            message.type == MessageType.VIDEO -> "Видео"
            message.type == MessageType.VOICE -> "Голосовое сообщение"
            else -> "Файл"
        }
        val title = if (conversation.type == com.mango.core.model.ConversationType.GROUP && sender != null) {
            "${conversation.title}: ${sender.displayName}"
        } else {
            conversation.title
        }

        if (database.userDao().currentUserId() != owner || sessionManager.currentUserId() != owner) return@withContext
        post(
            id = conversationId.hashCode(),
            channel = CHANNEL_MESSAGES,
            title = if (policy.isProtected) "Mango" else title,
            localOnly = policy.localOnly,
            text = text,
            intent = openIntent(MainActivity.EXTRA_CONVERSATION_ID, conversationId),
            actions = if (message != null && policy.allowQuickActions) listOf(
                NotificationCompat.Action.Builder(0, context.getString(R.string.notification_reply),
                    actionIntent(NotificationActionReceiver.REPLY, owner, conversationId, messageId, mutable = true))
                    .addRemoteInput(RemoteInput.Builder(NotificationActionReceiver.INPUT).setLabel(context.getString(R.string.notification_reply_hint)).build())
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setAuthenticationRequired(true)
                    .build(),
                NotificationCompat.Action.Builder(0, context.getString(R.string.notification_read),
                    actionIntent(NotificationActionReceiver.READ, owner, conversationId, messageId, mutable = false))
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
                    .setAuthenticationRequired(true)
                    .build(),
            ) else emptyList(),
        )
    }

    suspend fun showReminder(taskId: String) = withContext(Dispatchers.IO) {
        if (!sessionManager.restore()) return@withContext
        val settings = settingsStore.settings.first()
        if (!settings.taskNotificationsEnabled || !canPost()) return@withContext
        val owner = sessionManager.currentUserId() ?: return@withContext
        if (database.userDao().currentUserId() != owner) return@withContext
        val task = database.taskDao().findById(taskId) ?: return@withContext
        val due = task.remindAt ?: return@withContext
        if (task.deletedAt != null || task.status.isTerminal || due > System.currentTimeMillis() + 60_000) return@withContext
        if (task.createdBy != owner && database.taskDao().allAssigneesOf(taskId).none {
                it.userId == owner && it.assignedAt > (it.removedAt ?: Long.MIN_VALUE)
            }) return@withContext
        val inserted = database.notificationDao().insertIfAbsent(com.mango.core.database.entity.NotificationEntity(
            id = "reminder:$taskId:$due", userId = owner, type = com.mango.core.model.NotificationType.TASK_REMINDER,
            title = "Напоминание", body = task.title, conversationId = null, messageId = null, taskId = taskId,
            readAt = null, createdAt = System.currentTimeMillis(),
        ))
        if (inserted == -1L || sessionManager.currentUserId() != owner) return@withContext
        post(
            id = taskId.hashCode(),
            channel = CHANNEL_REMINDERS,
            title = "Напоминание",
            text = task.title,
            intent = openIntent(MainActivity.EXTRA_OPEN_TASKS, taskId),
        )
    }

    @Suppress("MissingPermission") // проверено в canPost()
    private fun post(id: Int, channel: String, title: String, text: String, intent: PendingIntent,
                     localOnly: Boolean = false,
                     actions: List<NotificationCompat.Action> = emptyList()) {
        // Синхронизация могла отозвать сессию, пока готовилось уведомление.
        if (sessionManager.currentAccessToken() == null) return
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setLocalOnly(localOnly)
            .setContentIntent(intent)
            // На экране блокировки — без содержимого, если текст скрыт настройкой.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, channel)
                .setLocalOnly(localOnly)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle("Mango")
                .setContentText(context.getString(R.string.notification_hidden)).build())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .apply { actions.forEach { addAction(it) } }
            .build()
        NotificationManagerCompat.from(context).notify(id, notification)
    }

    private fun actionIntent(action: String, owner: String, chat: String, message: String, mutable: Boolean): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .setData("mango-notification://action/$owner/$chat/${action.substringAfterLast('.')}".toUri())
            .putExtra(NotificationActionReceiver.OWNER, owner)
            .putExtra(NotificationActionReceiver.CHAT, chat)
            .putExtra(NotificationActionReceiver.MESSAGE, message)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or
            if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
    }

    private fun openIntent(extra: String, value: String): PendingIntent =
        PendingIntent.getActivity(
            context,
            value.hashCode(),
            Intent(context, MainActivity::class.java)
                .putExtra(extra, value)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private suspend fun isInForeground(): Boolean = withContext(Dispatchers.Main) {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_REMINDERS = "reminders"
    }
}
