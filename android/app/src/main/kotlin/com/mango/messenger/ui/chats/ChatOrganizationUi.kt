package com.mango.messenger.ui.chats

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mango.core.model.Conversation
import com.mango.core.network.dto.ChatFolderDto
import java.util.UUID

private val folderRules = mapOf(
    "manual" to "Только выбранные чаты",
    "direct" to "Личные чаты",
    "groups" to "Все группы",
    "unread" to "Непрочитанные",
    "favourites" to "Избранное",
)

private fun newFolder(chat: Conversation? = null) = ChatFolderDto(
    id = UUID.randomUUID().toString(), title = "", rule = "manual", version = 0,
    include = chat?.let { setOf(it.id.value) }.orEmpty(),
)

@Composable
internal fun ChatFilterBar(state: ChatsUiState, viewModel: ChatsViewModel) {
    var open by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ChatFolderDto?>(null) }
    val selected = state.folder
    val filters = rememberScrollState()
    LaunchedEffect(selected?.id) {
        if (state.filter == ChatFilter.ALL) filters.scrollTo(0)
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FilledTonalIconButton(onClick = { open = true }) {
                Icon(Icons.Outlined.Folder, "Выбрать или создать папку")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                Action("Все папки", Icons.Outlined.FolderOpen) {
                    open = false
                    viewModel.onFolderChange(null)
                }
                state.folders.forEach { folder ->
                    Action(folder.title, if (selected?.id == folder.id) Icons.Outlined.Check else Icons.Outlined.Folder) {
                        open = false
                        viewModel.onFolderChange(folder)
                    }
                }
                HorizontalDivider()
                Action("Новая папка", Icons.Outlined.CreateNewFolder) {
                    open = false
                    editing = newFolder()
                }
                if (selected != null) Action("Настроить папку", Icons.Outlined.Edit) {
                    open = false
                    editing = selected
                }
            }
        }
        Row(
            Modifier.weight(1f).horizontalScroll(filters).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChatFilter.entries.forEach { filter ->
                val count = when (filter) {
                    ChatFilter.UNREAD -> state.unreadCount
                    ChatFilter.ARCHIVE -> state.archiveCount
                    else -> 0
                }
                FilterChip(
                    selected = state.filter == filter,
                    onClick = { viewModel.onFilterChange(filter) },
                    label = { Text(if (count == 0) filter.label else "${filter.label} · $count") },
                )
            }
        }
    }
    if (selected != null) Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { editing = selected }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Outlined.Edit, "Настроить папку", Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(selected.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { viewModel.onFolderChange(null) }) {
            Icon(Icons.Outlined.Close, "Показать все папки")
        }
    }
    editing?.let { folder ->
        FolderEditor(folder, onDismiss = { editing = null }) { updated, delete ->
            editing = null
            viewModel.saveFolder(updated, delete, selectAfter = true)
        }
    }
}

@Composable
private fun Action(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = onClick,
    )
}

@Composable
internal fun ChatActions(chat: Conversation, folders: List<ChatFolderDto>, viewModel: ChatsViewModel) {
    var open by remember { mutableStateOf(false) }
    var chooseFolder by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf<ChatFolderDto?>(null) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.MoreVert, "Действия с чатом «${chat.title}»", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val pin = when {
                chat.isPinned -> "Открепить"
                chat.isArchived -> "Вернуть и закрепить"
                else -> "Закрепить сверху"
            }
            Action(pin, Icons.Outlined.PushPin) {
                open = false
                viewModel.organize(chat, ChatAction.PIN)
            }
            Action(if (chat.isArchived) "Вернуть из архива" else "В архив",
                if (chat.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive) {
                open = false
                viewModel.organize(chat, ChatAction.ARCHIVE)
            }
            Action(if (chat.isMuted) "Включить уведомления" else "Отключить уведомления",
                if (chat.isMuted) Icons.Outlined.Notifications else Icons.Outlined.NotificationsOff) {
                open = false
                viewModel.organize(chat, ChatAction.MUTE)
            }
            Action("Папки", Icons.Outlined.Folder) {
                open = false
                chooseFolder = true
            }
            HorizontalDivider()
            Action(if (chat.isFavourite) "Убрать из избранного" else "В избранное", Icons.Outlined.Star) {
                open = false
                viewModel.toggleFavourite(chat)
            }
            Action(if (chat.returnLater) "Снять напоминание" else "Вернуться к чату", Icons.Outlined.Schedule) {
                open = false
                viewModel.toggleReturnLater(chat)
            }
        }
    }
    if (chooseFolder) AlertDialog(
        onDismissRequest = { chooseFolder = false },
        title = { Text("Папки чата «${chat.title}»", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (folders.isEmpty()) Text("Создайте первую папку. Этот чат попадёт в неё сразу.")
                folders.forEach { folder ->
                    val selected = folder.containsChat(chat)
                    DropdownMenuItem(
                        text = { Text(folder.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = {
                            if (selected) Icon(Icons.Outlined.CheckBox, "Убрать из папки", tint = MaterialTheme.colorScheme.primary)
                            else Icon(Icons.Outlined.CheckBoxOutlineBlank, "Добавить в папку")
                        },
                        onClick = {
                            chooseFolder = false
                            viewModel.saveFolder(folder.toggle(chat), delete = false, selectAfter = false)
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                chooseFolder = false
                creating = newFolder(chat)
            }) { Text("Новая папка") }
        },
        dismissButton = { TextButton(onClick = { chooseFolder = false }) { Text("Закрыть") } },
    )
    creating?.let { folder ->
        FolderEditor(folder, onDismiss = { creating = null }) { updated, _ ->
            creating = null
            viewModel.saveFolder(updated, delete = false, selectAfter = false)
        }
    }
}

internal fun validFolderName(name: String): Boolean =
    name.trim().length in 1..40 && name.none { it.isISOControl() || it.code in 0x2028..0x202E || it.code in 0x2066..0x2069 }

@Composable
private fun FolderEditor(folder: ChatFolderDto, onDismiss: () -> Unit, onSave: (ChatFolderDto, Boolean) -> Unit) {
    var name by rememberSaveable(folder.id) { mutableStateOf(folder.title) }
    var rule by rememberSaveable(folder.id) { mutableStateOf(folder.rule) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Удалить папку «${folder.title}»?") },
            text = { Text("Все чаты и сообщения сохранятся.") },
            confirmButton = {
                TextButton(onClick = { onSave(folder, true) }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (folder.version == 0) "Новая папка" else "Настроить папку") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name, onValueChange = { if (it.length <= 40) name = it },
                    label = { Text("Название") }, singleLine = true,
                    isError = name.isNotEmpty() && !validFolderName(name),
                    supportingText = { Text("${name.length}/40") },
                )
                Text("Добавлять в папку", style = MaterialTheme.typography.titleSmall)
                folderRules.forEach { (key, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        leadingIcon = { RadioButton(selected = key == rule, onClick = null) },
                        onClick = { rule = key },
                    )
                }
                Text("Выбор отдельных чатов доступен в меню чата. Папки видны только вам.",
                    style = MaterialTheme.typography.bodySmall)
                if (folder.version > 0) TextButton(onClick = { confirmDelete = true }) {
                    Text("Удалить папку", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = validFolderName(name) && rule in folderRules,
                onClick = { onSave(folder.copy(title = name.trim(), rule = rule), false) },
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
