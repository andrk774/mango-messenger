package com.mango.messenger.ui.tasks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoardsScreen(onBack: () -> Unit, onTask: (String) -> Unit, onMembers: (String) -> Unit,
    modifier: Modifier = Modifier, model: BoardsViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val board = state.detail
    var createBoard by rememberSaveable { mutableStateOf(false) }
    var editBoard by remember { mutableStateOf(false) }
    var deleteBoard by remember { mutableStateOf(false) }
    var newCardColumn by rememberSaveable { mutableStateOf<String?>(null) }
    var moveCardId by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { model.refresh() }
    BackHandler(board != null) { model.back() }
    Scaffold(modifier = modifier, topBar = {
        TopAppBar(title = { Text(board?.summary?.title ?: "Доски", maxLines=1, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { if (board != null) model.back() else onBack() }, enabled = !state.busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, if (board != null) "Все доски" else "Назад") } },
            actions = {
                IconButton(onClick = model::refresh, enabled = !state.busy) { Icon(Icons.Default.Refresh, "Обновить доски") }
                if (board != null) Box {
                    IconButton(onClick = { menu = true }, enabled = !state.busy) { Icon(Icons.Default.MoreVert, "Действия с доской") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        board.summary.chat?.let { chat -> DropdownMenuItem(text = { Text("Участники") }, onClick = { menu = false; onMembers(chat) }) }
                        if (board.summary.owner == state.user) {
                            DropdownMenuItem(text = { Text("Название и колонки") }, onClick = { menu = false; editBoard = true })
                            DropdownMenuItem(text = { Text("Удалить доску", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; deleteBoard = true })
                        }
                        DropdownMenuItem(text = { Text("Все доски") }, onClick = { menu = false; model.back() })
                    }
                }
            })
    }, floatingActionButton = {
        if (board == null) ExtendedFloatingActionButton(onClick = { createBoard = true }, modifier = Modifier.semantics { contentDescription = "Новая доска" }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Новая доска") })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let { message ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.padding(12.dp)) {
                    Column(Modifier.padding(12.dp)) { Text(message, color = MaterialTheme.colorScheme.onErrorContainer); TextButton(onClick = model::refresh, enabled = !state.busy) { Text("Обновить") } }
                }
            }
            if (board == null) BoardDirectory(state.boards, state.busy, model::open)
            else key(board.summary.id) { BoardColumns(board, state.busy, onOpen = { model.openTask(it.id, onTask) }, onAdd = { newCardColumn = it }, onMove = { moveCardId = it.id }) }
        }
    }
    if (createBoard) {
        val draftId = rememberSaveable { UUID.randomUUID().toString() }
        var title by rememberSaveable { mutableStateOf("") }
        var chat by rememberSaveable { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { if (!state.busy) createBoard = false }, title = { Text("Новая доска") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(title, { title = it.take(120) }, label = { Text("Название") })
                Text("Кому доступна", Modifier.padding(top = 16.dp))
                TextButton(onClick = { chat = null }) { Text(if (chat == null) "✓ Только мне" else "Только мне") }
                state.chats.forEach { (id, name) -> TextButton(onClick = { chat = id }) { Text((if (chat == id) "✓ " else "") + name) } }
                Text("Участники выбранного чата получают доступ к доске.", style = MaterialTheme.typography.bodySmall)
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(enabled = title.isNotBlank() && !state.busy, onClick = { model.create(title, chat, draftId) { createBoard = false } }) { Text("Создать") } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { createBoard = false }) { Text("Отмена") } })
    }
    if (editBoard && board != null) {
        var title by remember { mutableStateOf(board.summary.title) }
        var columns by remember { mutableStateOf(board.columns) }
        AlertDialog(onDismissRequest = { if (!state.busy) editBoard = false }, title = { Text("Доска и колонки") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(title, { title = it.take(120) }, label = { Text("Название доски") })
                columns.forEach { column ->
                    OutlinedTextField(column.title, { value -> columns = columns.map { if (it.id == column.id) it.copy(title = value.take(80)) else it } }, label = { Text("Колонка") })
                    if (board.cards.none { it.column == column.id } && columns.size > 1) TextButton(onClick = { columns = columns.filterNot { it.id == column.id } }) { Text("Убрать пустую колонку") }
                }
                TextButton(enabled = columns.size < 20, onClick = { columns = columns + BoardColumn(UUID.randomUUID().toString(), "Новая колонка") }) { Text("+ Колонка") }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(enabled = title.isNotBlank() && validBoardColumns(columns) && !state.busy, onClick = { model.settings(title, columns) { editBoard = false } }) { Text("Сохранить") } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { editBoard = false }) { Text("Отмена") } })
    }
    if (deleteBoard) AlertDialog(onDismissRequest = { if (!state.busy) deleteBoard = false }, title = { Text("Удалить доску?") }, text = { Text("Доска исчезнет у участников. Сами задачи сохранятся.") },
        confirmButton = { TextButton(enabled = !state.busy, onClick = { model.delete { deleteBoard = false } }) { Text("Удалить") } }, dismissButton = { TextButton(enabled = !state.busy, onClick = { deleteBoard = false }) { Text("Отмена") } })
    newCardColumn?.let { column ->
        var title by rememberSaveable { mutableStateOf("") }
        var description by rememberSaveable { mutableStateOf("") }
        AlertDialog(onDismissRequest = { if (!state.busy) newCardColumn = null }, title = { Text("Новая карточка") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(title, { title = it.take(200) }, label = { Text("Название") })
                OutlinedTextField(description, { description = it.take(4000) }, label = { Text("Описание") })
                Text("Откройте созданную карточку, чтобы назначить исполнителей, срок и добавить комментарии.")
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(enabled = title.isNotBlank() && !state.busy, onClick = { model.createCard(title, description, column) { newCardColumn = null } }) { Text("Создать") } }, dismissButton = { TextButton(enabled = !state.busy, onClick = { newCardColumn = null }) { Text("Отмена") } })
    }
    board?.cards?.find { it.id == moveCardId }?.let { card ->
        board?.let { detail -> MoveBoardCardDialog(card, detail, state.busy, state.error,
            onDismiss = { moveCardId = null }, onRefresh = model::refresh,
            onMove = { column, position -> model.move(card, column, position) { moveCardId = null } }) }
    }
}
