package com.mango.messenger.ui.misc

import android.app.TimePickerDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mango.core.database.MangoDatabase
import com.mango.core.designsystem.component.EmptyState
import com.mango.core.designsystem.component.MangoTopAppBar
import com.mango.core.network.api.InboxNotice
import com.mango.core.network.api.NoticeAction
import com.mango.core.network.api.NoticePage
import com.mango.core.network.api.NoticePreferences
import com.mango.core.network.api.NotificationApi
import com.mango.core.network.auth.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

@HiltViewModel
class NotificationsViewModel @Inject constructor(
    database: MangoDatabase,
    private val api: NotificationApi,
    private val session: SessionManager,
) : ViewModel() {
    private val dao = database.notificationDao()
    private var owner: String? = null
    val local = combine(dao.observeAll(), session.sessionUserId) { rows, me ->
        rows.filter { it.userId == me }
    }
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

    private fun request(task: suspend (String) -> Unit) {
        if (busy) return
        busy = true
        status = null
        viewModelScope.launch {
            try {
                val uid = session.currentUserId() ?: return@launch
                if (owner != uid) {
                    owner = uid
                    page = null
                    preferences = null
                }
                task(uid)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "Не удалось обновить данные. Проверьте подключение."
            } finally {
                busy = false
            }
        }
    }

    private suspend fun fetch(uid: String, more: Boolean = false) {
        val prior = page?.items.orEmpty().takeIf { more }.orEmpty()
        val result = api.inbox(prior.lastOrNull()?.id, unread)
        if (session.currentUserId() == uid) {
            page = result.copy(items = (prior + result.items).distinctBy { it.id })
        }
    }

    fun refresh(more: Boolean = false, onlyUnread: Boolean = unread) = request { uid ->
        if (unread != onlyUnread) page = null
        unread = onlyUnread
        fetch(uid, more)
    }

    fun action(verb: String, row: InboxNotice? = null) = request { uid ->
        api.act(NoticeAction(verb, row?.id))
        if (session.currentUserId() != uid) return@request
        when (verb) {
            "readAll" -> dao.readInbox(uid, System.currentTimeMillis())
            "clearRead" -> dao.clearReadInbox(uid)
            "read" -> row?.messageId?.let { dao.markRead(listOf("message:" + it), System.currentTimeMillis()) }
            "remove" -> row?.messageId?.let { dao.removeFromInbox(uid, "message:" + it) }
        }
        fetch(uid)
    }

    fun markLocal(id: String) {
        viewModelScope.launch { dao.markRead(listOf(id), System.currentTimeMillis()) }
    }

    fun settings() = request { uid ->
        val result = api.settings()
        if (session.currentUserId() == uid) preferences = result
    }

    fun closeSettings() { preferences = null }

    fun save(prefs: NoticePreferences) = request { uid ->
        api.save(prefs)
        if (session.currentUserId() == uid) {
            preferences = null
            status = "Настройки сохранены"
        }
    }
}

private val shortDate = DateTimeFormatter.ofPattern("dd.MM · HH:mm")
private fun dateText(value: String): String = runCatching {
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(shortDate)
}.getOrDefault("")

@Composable
fun NotificationsScreen(
    onConversation: (String) -> Unit,
    onTask: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NotificationsViewModel = hiltViewModel(),
) {
    val local by viewModel.local.collectAsStateWithLifecycle(emptyList())
    val page = viewModel.page
    val unread = viewModel.unread
    val enabled = !viewModel.busy
    val entries = page?.items.orEmpty()
    val fallback = local.filter { (page == null || it.messageId == null) && (!unread || it.readAt == null) }
    var confirmClear by remember { mutableStateOf(false) }
    // Refresh when this screen returns to the foreground. Never poll from the back stack.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            viewModel.refresh()
            while (true) {
                delay(45000)
                if (viewModel.preferences == null && (viewModel.page?.items?.size ?: 0) <= 30)
                    viewModel.refresh()
            }
        }
    }
    Scaffold(modifier = modifier, topBar = {
        MangoTopAppBar(title = "Уведомления", actions = {
            TextButton(onClick = viewModel::settings, enabled = enabled) { Text("Настройки") }
        })
    }) { padding ->
        Column(Modifier.padding(padding)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(!unread, { viewModel.refresh(onlyUnread = false) }, { Text("Все") }, enabled = enabled)
                Spacer(Modifier.width(8.dp))
                FilterChip(unread, { viewModel.refresh(onlyUnread = true) }, {
                    Text("Новые · " + ((page?.unread ?: 0) + fallback.count { it.readAt == null }))
                }, enabled = enabled)
                Spacer(Modifier.weight(1f))
                TextButton({ viewModel.refresh() }, enabled = enabled) { Text("Обновить") }
            }
            if (!enabled) LinearProgressIndicator(Modifier.fillMaxWidth())
            viewModel.status?.let { Text(it, Modifier.padding(12.dp)) }
            if (page == null && local.isNotEmpty()) Text("На этом устройстве", Modifier.padding(12.dp))
            if (page != null && (page.unread > 0 || fallback.any { it.readAt == null })) {
                TextButton({ viewModel.action("readAll") }, enabled = enabled) { Text("Прочитать все") }
            }
            if (entries.isEmpty() && fallback.isEmpty() && enabled) {
                EmptyState(
                    icon = Icons.Outlined.Notifications,
                    title = if (unread) "Всё прочитано" else "Уведомлений нет",
                    description = "Здесь появятся сообщения, задачи и новости Mango.",
                )
            }
            LazyColumn {
                items(entries, key = { it.id }) { item ->
                    ListItem(
                        headlineContent = {
                            Text((if (item.read) "" else "● ") + item.title + (if (item.official) "  ✓" else ""))
                        },
                        overlineContent = { Text(if (item.official) "Официальное уведомление" else dateText(item.createdAt)) },
                        supportingContent = { Text(item.body) },
                        modifier = Modifier.clickable(enabled = enabled) {
                            if (!item.read) viewModel.action("read", item)
                            item.conversationId?.let(onConversation) ?: item.taskId?.let(onTask)
                        },
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                        if (!item.read) TextButton({ viewModel.action("read", item) }, enabled = enabled) { Text("Прочитать") }
                        TextButton({ viewModel.action("remove", item) }, enabled = enabled) { Text("Убрать") }
                    }
                    HorizontalDivider()
                }
                if (page?.hasMore == true) item {
                    TextButton({ viewModel.refresh(more = true) }, Modifier.fillMaxWidth(), enabled) { Text("Показать ещё") }
                }
                items(fallback, key = { "local-" + it.id }) { item ->
                    ListItem(
                        headlineContent = { Text((if (item.readAt == null) "● " else "") + item.title) },
                        overlineContent = { Text(dateText(Instant.ofEpochMilli(item.createdAt).toString())) },
                        supportingContent = { Text(item.body.orEmpty()) },
                        modifier = Modifier.clickable {
                            viewModel.markLocal(item.id)
                            item.conversationId?.let(onConversation) ?: item.taskId?.let(onTask)
                        },
                    )
                    HorizontalDivider()
                }
                if (page != null && !unread && (entries.any { it.read } || fallback.any { it.readAt != null })) item {
                    TextButton({ confirmClear = true }, Modifier.fillMaxWidth(), enabled) { Text("Очистить просмотренные") }
                }
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Убрать просмотренные уведомления?") },
        text = { Text("Сообщения и задачи сохранятся.") },
        confirmButton = { TextButton({ confirmClear = false; viewModel.action("clearRead") }) { Text("Убрать") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Отмена") } },
    )
    viewModel.preferences?.let {
        PushPreferences(it, enabled, viewModel.status, viewModel::save, viewModel::closeSettings)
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
    val local = ZoneId.systemDefault().id
    val context = LocalContext.current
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
                Preference("Сообщения", prefs.chats) { prefs = prefs.copy(chats = it) }
                Preference("Задачи", prefs.tasks) { prefs = prefs.copy(tasks = it) }
                Preference("Сервис Mango", prefs.service) { prefs = prefs.copy(service = it) }
                Preference("Команда Mango", prefs.team) { prefs = prefs.copy(team = it) }
                Preference("Тихие часы", prefs.quiet) {
                    prefs = prefs.copy(quiet = it, zone = if (it && !initial.quiet) local else prefs.zone)
                }
                if (prefs.quiet) {
                    Row {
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
