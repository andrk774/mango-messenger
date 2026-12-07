package com.mango.messenger.ui.tasks

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal fun boardCardMatches(card: BoardCard, query: String): Boolean = query.trim().let { q ->
    q.isEmpty() || card.title.contains(q, true) || card.tags.any { it.contains(q, true) } || card.assignees.contains(q, true)
}

@Composable
internal fun BoardDirectory(boards: List<BoardSummary>, busy: Boolean, onOpen: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("all") }
    val visible = boards.filter { it.title.contains(query.trim(), true) && (kind == "all" || (it.chat == null) == (kind == "personal")) }
    Column(Modifier.fillMaxSize()) {
        BoardSearch(query, { query = it }, "Найти доску")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("all" to "Все", "personal" to "Личные", "team" to "Командные").forEach { (key, label) ->
                FilterChip(selected = kind == key, onClick = { kind = key }, label = { Text(label) })
            }
        }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (visible.isEmpty() && !busy) item {
                BoardEmpty(if (boards.isEmpty()) "Первая доска — первый шаг" else "Доски не найдены",
                    if (boards.isEmpty()) "Нажмите «Новая доска», чтобы собрать личные задачи или работу команды." else "Измените запрос или выберите другой фильтр.")
            }
            items(visible, key = { it.id }) { b ->
                OutlinedCard(onClick = { onOpen(b.id) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                            Icon(Icons.Default.Dashboard, null, Modifier.padding(12.dp).size(24.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(b.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(5.dp))
                            Text(if (b.chat == null) "Личная доска" else "Командная доска", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Default.ChevronRight, null)
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardSearch(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Clear, "Очистить поиск") } },
        shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
internal fun BoardColumns(board: BoardDetail, busy: Boolean, onOpen: (BoardCard) -> Unit, onAdd: (String) -> Unit, onMove: (BoardCard) -> Unit) {
    var query by rememberSaveable(board.summary.id) { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        BoardSearch(query, { query = it }, "Карточки, теги и исполнители")
        if (query.isNotBlank()) {
            val found = board.cards.filter { boardCardMatches(it, query) }
            Text("Найдено: ${found.size} · во всех колонках", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (found.isEmpty()) item { BoardEmpty("Ничего не найдено", "Попробуйте другое название, тег или имя исполнителя.") }
                items(found, key = { it.id }) { card ->
                    Column { Text(board.columns.find { it.id == card.column }?.title.orEmpty(), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 6.dp)); BoardTaskCard(card, busy, onOpen, onMove) }
                }
            }
        } else if (board.columns.isEmpty()) {
            BoardEmpty("Пока нет колонок", "Владелец доски может добавить их через меню «Название и колонки».")
        } else BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth < 600.dp) {
                val pager = rememberPagerState(pageCount = { board.columns.size })
                val scope = rememberCoroutineScope()
                val page = pager.currentPage.coerceIn(board.columns.indices)
                Column(Modifier.fillMaxSize()) {
                    ScrollableTabRow(selectedTabIndex = page, edgePadding = 16.dp) {
                        board.columns.forEachIndexed { index, column ->
                            Tab(selected = page == index, onClick = { scope.launch { pager.animateScrollToPage(index) } },
                                text = { Text("${column.title} · ${board.cards.count { it.column == column.id }}", maxLines = 2, overflow = TextOverflow.Ellipsis) })
                        }
                    }
                    HorizontalPager(state = pager, modifier = Modifier.weight(1f), key = { board.columns[it].id }) { index ->
                        BoardColumnPanel(board.columns[index], board.cards, busy, onOpen, onAdd, onMove, Modifier.fillMaxSize().padding(12.dp))
                    }
                }
            } else {
                Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    board.columns.forEach { column -> BoardColumnPanel(column, board.cards, busy, onOpen, onAdd, onMove, Modifier.width(310.dp).fillMaxHeight()) }
                }
            }
        }
    }
}

@Composable
private fun BoardColumnPanel(column: BoardColumn, all: List<BoardCard>, busy: Boolean, onOpen: (BoardCard) -> Unit, onAdd: (String) -> Unit, onMove: (BoardCard) -> Unit, modifier: Modifier) {
    val cards = all.filter { it.column == column.id }.sortedBy { it.position }
    Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(column.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { onAdd(column.id) }, enabled = !busy) { Icon(Icons.Default.Add, "Добавить карточку: ${column.title}") }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                if (cards.isEmpty()) item { BoardEmpty("Здесь пока пусто", "Добавьте карточку кнопкой «+» или переместите её из другой колонки.") }
                items(cards, key = { it.id }) { card -> BoardTaskCard(card, busy, onOpen, onMove) }
            }
        }
    }
}

@Composable
private fun BoardTaskCard(card: BoardCard, busy: Boolean, onOpen: (BoardCard) -> Unit, onMove: (BoardCard) -> Unit) {
    OutlinedCard(onClick = { onOpen(card) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (card.tags.isNotEmpty()) Text(card.tags.joinToString(" · "), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            Text(card.title, style = MaterialTheme.typography.titleMedium)
            if (card.assignees.isNotEmpty()) Text(card.assignees, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (card.due.isNotEmpty()) {
                val date = runCatching { LocalDate.parse(card.due.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.forLanguageTag("ru"))) }.getOrDefault(card.due.take(10))
                Text("Срок: $date", style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (card.comments > 0) "Комментарии: ${card.comments}" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { onMove(card) }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Default.SwapHoriz, null, Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Перенести") }
            }
        }
    }
}

@Composable
private fun BoardEmpty(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun MoveBoardCardDialog(card: BoardCard, board: BoardDetail, busy: Boolean, error: String?, onDismiss: () -> Unit, onRefresh: () -> Unit, onMove: (String, Int) -> Unit) {
    var column by rememberSaveable(card.id) { mutableStateOf(card.column) }
    var position by rememberSaveable(card.id) { mutableIntStateOf(card.position) }
    var expanded by remember { mutableStateOf(false) }
    val others = board.cards.filter { it.column == column && it.id != card.id }.sortedBy { it.position }
    val selected = position.coerceIn(0, others.size)
    fun positionLabel(index: Int) = if (index == 0) "В начало колонки" else if (index == others.size) "В конец колонки" else "Перед: ${others[index].title}"
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("Перенести карточку") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(card.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 12.dp))
            board.columns.forEach { c ->
                Row(Modifier.fillMaxWidth().selectable(selected = column == c.id, enabled = !busy, role = Role.RadioButton, onClick = { column = c.id; position = board.cards.count { it.column == c.id && it.id != card.id } }).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = column == c.id, onClick = null, enabled = !busy, modifier = Modifier.size(48.dp)); Text(c.title, Modifier.weight(1f))
                }
            }
            Text("Положение", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
            Box { OutlinedButton(onClick = { expanded = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(positionLabel(selected), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) { (0..others.size).forEach { index -> DropdownMenuItem(text = { Text(positionLabel(index), maxLines = 2, overflow = TextOverflow.Ellipsis) }, onClick = { position = index; expanded = false }) } }
            }
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
                TextButton(onClick = onRefresh, enabled = !busy) { Text("Обновить доску") }
            }
        }
    }, confirmButton = { TextButton(enabled = !busy && board.columns.any { it.id == column }, onClick = { onMove(column, selected) }) { Text(if (busy) "Переносим…" else "Перенести") } }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Отмена") } })
}
