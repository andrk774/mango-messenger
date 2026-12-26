package com.mango.messenger.ui.misc

import android.app.TimePickerDialog
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.mango.core.database.MangoDatabase
import com.mango.core.database.entity.NotificationEntity
import com.mango.core.designsystem.component.EmptyState
import com.mango.core.designsystem.component.MangoTopAppBar
import com.mango.core.network.api.InboxNotice
import com.mango.core.network.api.NoticeAction
import com.mango.core.network.api.NoticePage
import com.mango.core.network.api.NoticePreferences
import com.mango.core.network.api.NotificationApi
import com.mango.core.network.api.nextPage
import com.mango.core.network.auth.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@HiltViewModel
class NotificationsViewModel @Inject constructor(
    database: MangoDatabase,
    private val api: NotificationApi,
    private val session: SessionManager,
) : ViewModel() {
    private val dao = database.notificationDao()
    private var running: Job? = null
    var owner by mutableStateOf<String?>(null)
        private set
    var local by mutableStateOf<List<NotificationEntity>>(emptyList())
        private set
    var badgeCount by mutableStateOf(0)
        private set
    var offline by mutableStateOf(false)
        private set
    var page by mutableStateOf<NoticePage?>(null)
        private set
    var preferences by mutableStateOf<NoticePreferences?>(null)
        private set
    var unread by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch {
            session.sessionUserId.distinctUntilChanged().collect { uid ->
                running?.cancel()
                running = null
                owner = uid
                badgeCount = 0
                busy = false
                unread = false
                offline = false
                preferences = null
                status = null
                page = null
                local = emptyList()
            }
        }
    }

    suspend fun watchLocal(uid: String) {
        dao.observeInbox(uid).collect { if (owner == uid) local = it }
    }

    private fun request(task: suspend (String) -> Unit) {
        val uid = owner ?: return
        if (busy) return
        busy = true
        status = null
        running = viewModelScope.launch {
            try {
                if (session.currentUserId() == uid) task(uid)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (owner != uid) return@launch
                status = if (failure is java.io.IOException) "Нет связи с сервером. Попробуйте ещё раз."
                else "Не удалось обновить уведомления. Повторите попытку."
            } finally {
                if (owner == uid) busy = false
            }
        }
    }

    private suspend fun fetch(uid: String, more: Boolean = false) {
        val previous = if (more) page else null
        val result = try {
            api.nextPage(previous?.items?.lastOrNull()?.id, unread) ?: run {
                if (owner != uid) return
                fetch(uid)
                if (owner == uid) status = "Лента изменилась. Показаны последние уведомления."
                return
            }
        } catch (e: java.io.IOException) {
            if (owner == uid) offline = true
            throw e
        }
        if (session.currentUserId() != uid || owner != uid) return
        offline = false
        page = result.copy(items = (previous?.items.orEmpty() + result.items).distinctBy { it.id })
        val read = result.items.filter { it.read }.mapNotNull { it.messageId?.let { id -> "message:$id" } }
        if (read.isNotEmpty()) dao.readEntries(uid, read, System.currentTimeMillis())
    }

    fun refreshBadge() = request { uid ->
        val result = api.unreadCount()
        if (session.currentUserId() == uid && owner == uid) badgeCount = result.unread
    }

    fun refresh(more: Boolean = false, onlyUnread: Boolean = unread) = request { uid ->
        if (unread != onlyUnread) page = null
        unread = onlyUnread
        fetch(uid, more)
    }

    fun action(verb: String, row: InboxNotice? = null) = request { uid ->
        if (page == null) return@request
        api.act(NoticeAction(verb, row?.id))
        if (session.currentUserId() != uid || owner != uid) return@request
        // Retain the loaded pages and the scroll anchor after a successful mutation.
        page = page?.afterAction(verb, row?.id, unread)
        when (verb) {
            "readAll" -> dao.readInbox(uid, System.currentTimeMillis())
            "clearRead" -> dao.clearReadInbox(uid)
            "read" -> row?.messageId?.let { dao.readEntries(uid, listOf("message:$it"), System.currentTimeMillis()) }
            "remove" -> row?.messageId?.let { dao.removeFromInbox(uid, "message:$it") }
        }
        if (page?.items?.isEmpty() == true && page?.hasMore == true) fetch(uid)
    }

    fun markLocal(item: NotificationEntity, remove: Boolean = false) = request { uid ->
        if (item.userId != uid) return@request
        if (remove) dao.removeFromInbox(uid, item.id)
        else dao.readEntries(uid, listOf(item.id), System.currentTimeMillis())
    }

    fun settings() = request { uid ->
        val result = api.settings()
        if (session.currentUserId() == uid) preferences = result
    }

    fun closeSettings() { if (!busy) preferences = null }

    fun save(prefs: NoticePreferences) = request { uid ->
        api.save(prefs)
        if (session.currentUserId() == uid) {
            preferences = null
            status = "Настройки сохранены"
        }
    }
}

internal fun NoticePage.afterAction(verb: String, id: String?, onlyUnread: Boolean): NoticePage {
    val updated = when (verb) {
        "read" -> items.map { if (it.id == id) it.copy(read = true) else it }
        "readAll" -> items.map { it.copy(read = true) }
        "remove" -> items.filterNot { it.id == id }
        "clearRead" -> items.filterNot { it.read }
        else -> return this
    }
    val left = when {
        verb == "readAll" -> 0
        (verb == "read" || verb == "remove") && items.any { it.id == id && !it.read } -> (unread - 1).coerceAtLeast(0)
        else -> unread
    }
    return copy(
        items = if (onlyUnread) updated.filterNot { it.read } else updated,
        unread = left,
        hasMore = hasMore && (!onlyUnread || left > 0),
    )
}

private val shortDate = DateTimeFormatter.ofPattern("dd.MM · HH:mm")
private fun dateText(value: String): String = runCatching {
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(shortDate)
}.getOrDefault("")

private fun NotificationsViewModel.deviceRows(): List<NotificationEntity> =
    local.filter { it.messageId == null || (offline && page == null) }

private fun NotificationsViewModel.totalUnread(): Int =
    (page?.unread ?: 0) + deviceRows().count { it.readAt == null }

@Composable
private fun WatchInbox(viewModel: NotificationsViewModel, badgeOnly: Boolean = false) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val owner = viewModel.owner ?: return
    LaunchedEffect(lifecycle, owner, badgeOnly) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            launch { viewModel.watchLocal(owner) }
            while (true) {
                if (badgeOnly) viewModel.refreshBadge()
                else if (viewModel.preferences == null && (viewModel.page?.items?.size ?: 0) <= 30) viewModel.refresh()
                delay(45_000)
            }
        }
    }
}

@Composable
fun NotificationBell(onOpen: () -> Unit, viewModel: NotificationsViewModel = hiltViewModel()) {
    WatchInbox(viewModel, badgeOnly = true)
    val count = viewModel.badgeCount + viewModel.deviceRows().count { it.readAt == null }
    IconButton(onClick = onOpen) {
        BadgedBox(badge = {
            if (count > 0) Badge { Text(if (count > 99) "99+" else count.toString()) }
        }) {
            Icon(Icons.Outlined.Notifications, if (count > 0) "Непрочитанных уведомлений $count" else "Уведомления")
        }
    }
}

@Composable
fun NotificationsScreen(
    onConversation: (String) -> Unit,
    onTask: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NotificationsViewModel = hiltViewModel(),
) {
    WatchInbox(viewModel)
    val page = viewModel.page
    val unread = viewModel.unread
    val enabled = !viewModel.busy && viewModel.owner != null
    val entries = page?.items.orEmpty()
    val fallback = viewModel.deviceRows().filter { !unread || it.readAt == null }
    val total = viewModel.totalUnread()
    var confirmClear by remember(viewModel.owner) { mutableStateOf(false) }
    Scaffold(modifier = modifier, topBar = {
        MangoTopAppBar(title = "Уведомления", onNavigateBack = onBack, actions = {
            IconButton(onClick = viewModel::settings, enabled = enabled) {
                Icon(Icons.Outlined.Settings, "Настройки уведомлений")
            }
        })
    }) { padding ->
        Column(Modifier.padding(padding)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    FilterChip(!unread, { viewModel.refresh(onlyUnread = false) }, { Text("Все") }, enabled = enabled)
                    Spacer(Modifier.width(8.dp))
                    FilterChip(unread, { viewModel.refresh(onlyUnread = true) }, {
                        Text("Новые · $total")
                    }, enabled = enabled)
                }
                IconButton({ viewModel.refresh() }, enabled = enabled) { Icon(Icons.Default.Refresh, "Обновить") }
            }
            if (viewModel.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (viewModel.preferences == null) viewModel.status?.let {
                Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
            }
            if (page != null && total > 0) {
                TextButton({ viewModel.action("readAll") }, enabled = enabled) { Text("Прочитать все") }
            }
            if (entries.isEmpty() && fallback.isEmpty() && page != null && enabled) {
                EmptyState(
                    icon = Icons.Outlined.Notifications,
                    title = if (unread) "Всё прочитано" else "Уведомлений нет",
                    description = "Здесь появятся сообщения, задачи и новости Mango.",
                )
            }
            key(viewModel.owner, unread) {
                LazyColumn {
                    if (fallback.isNotEmpty()) item {
                        Text(
                            "На этом устройстве", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    items(fallback, key = { "local-" + it.id }) { item ->
                        NoticeRow(
                            title = item.title,
                            body = if (item.messageId != null) "Новое сообщение" else item.body.orEmpty(),
                            time = dateText(Instant.ofEpochMilli(item.createdAt).toString()),
                            read = item.readAt != null, official = false, enabled = enabled,
                            onOpen = {
                                if (item.readAt == null) viewModel.markLocal(item)
                                item.conversationId?.let(onConversation) ?: item.taskId?.let(onTask)
                            },
                            onRead = { viewModel.markLocal(item) },
                            onRemove = { viewModel.markLocal(item, remove = true) },
                        )
                    }
                    if (entries.isNotEmpty() && fallback.isNotEmpty()) item {
                        Text(
                            "В Messenger", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    items(entries, key = { it.id }) { item ->
                        NoticeRow(
                            title = item.title, body = item.body, time = dateText(item.createdAt),
                            read = item.read, official = item.official, enabled = enabled,
                            onOpen = {
                                if (!item.read) viewModel.action("read", item)
                                item.conversationId?.let(onConversation) ?: item.taskId?.let(onTask)
                            },
                            onRead = { viewModel.action("read", item) },
                            onRemove = { viewModel.action("remove", item) },
                        )
                    }
                    if (page?.hasMore == true) item {
                        TextButton({ viewModel.refresh(more = true) }, Modifier.fillMaxWidth(), enabled) { Text("Показать ещё") }
                    }
                    if (page != null && !unread && (entries.any { it.read } || fallback.any { it.readAt != null })) item {
                        TextButton({ confirmClear = true }, Modifier.fillMaxWidth(), enabled) { Text("Очистить просмотренные") }
                    }
                }
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Убрать просмотренные уведомления?") },
        text = { Text("Сообщения и задачи сохранятся.") },
        confirmButton = { TextButton({ confirmClear = false; viewModel.action("clearRead") }, enabled = enabled) { Text("Убрать") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Отмена") } },
    )
    viewModel.preferences?.let {
        PushPreferences(it, enabled, viewModel.status, viewModel::save, viewModel::closeSettings)
    }
}

@Composable
private fun NoticeRow(
    title: String, body: String, time: String,
    read: Boolean, official: Boolean, enabled: Boolean,
    onOpen: () -> Unit, onRead: () -> Unit, onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = if (read) colors.surfaceContainerLow else colors.primaryContainer.copy(alpha = .48f),
    ) {
        Column {
            Column(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onOpen).padding(14.dp, 12.dp, 14.dp, 4.dp)) {
                Text(
                    if (official) "Официальное · $time" else time,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (official) colors.primary else colors.onSurfaceVariant,
                )
                Text(
                    title, style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (read) FontWeight.Medium else FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(body, style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis)
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.End,
            ) {
                if (!read) TextButton(onRead, enabled = enabled) { Text("Прочитать") }
                TextButton(onRemove, enabled = enabled) { Text("Убрать", color = colors.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun PushPreferences(
    initial: NoticePreferences,
    enabled: Boolean,
    error: String?,
    save: (NoticePreferences) -> Unit,
    close: () -> Unit,
) {
    var prefs by remember(initial) { mutableStateOf(initial) }
    val local = ZoneId.systemDefault().id.takeIf { it in ZoneId.getAvailableZoneIds() } ?: "UTC"
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var allowed by remember { mutableStateOf(true) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            allowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }
    fun pick(value: Int, change: (Int) -> Unit) {
        TimePickerDialog(context, { _, h, m -> change(h * 60 + m) }, value / 60, value % 60, true).show()
    }
    fun clock(value: Int) = "%02d:%02d".format(value / 60, value % 60)
    val valid = prefs.from != prefs.to
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Push-уведомления") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Для всех устройств. В ленте события сохранятся.")
                if (!allowed) {
                    Text("На этом телефоне показ уведомлений отключён.", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
                    }) { Text("Открыть настройки Android") }
                }
                Preference("Сообщения", prefs.chats) { prefs = prefs.copy(chats = it) }
                Preference("Задачи", prefs.tasks) { prefs = prefs.copy(tasks = it) }
                Preference("Сервис Mango", prefs.service) { prefs = prefs.copy(service = it) }
                Preference("Команда Mango", prefs.team) { prefs = prefs.copy(team = it) }
                Preference("Тихие часы", prefs.quiet) {
                    prefs = prefs.copy(quiet = it, zone = if (it && !initial.quiet) local else prefs.zone)
                }
                if (prefs.quiet) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ pick(prefs.from) { prefs = prefs.copy(from = it) } }) { Text("С " + clock(prefs.from)) }
                        TextButton({ pick(prefs.to) { prefs = prefs.copy(to = it) } }) { Text("До " + clock(prefs.to)) }
                    }
                    Text(prefs.zone)
                    if (prefs.zone != local) TextButton({ prefs = prefs.copy(zone = local) }) { Text("Часовой пояс телефона") }
                    if (!valid) Text("Укажите разное время начала и окончания")
                }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton({ save(prefs) }, enabled = enabled && valid) { Text("Сохранить") } },
        dismissButton = { TextButton(close, enabled = enabled) { Text("Отмена") } },
    )
}

@Composable
private fun Preference(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, change)
    }
}
