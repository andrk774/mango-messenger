package com.mango.messenger.ui.conversation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private val searchDate = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private val searchTime = DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm")

@Composable
private fun MatchedText(text: String, token: String) {
    val highlight = SpanStyle(
        background = MaterialTheme.colorScheme.tertiaryContainer,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
    )
    Text(buildAnnotatedString {
        append(text)
        if (token.isNotEmpty()) {
            var start = 0
            repeat(30) {
                val at = text.indexOf(token, start, ignoreCase = true)
                if (at < 0) return@buildAnnotatedString
                start = at + token.length
                addStyle(highlight, at, start)
            }
        }
    }, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun MessageSearchDialog(viewModel: ConversationViewModel, onDismiss: () -> Unit) {
    val chat by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val protectedChat = chat.conversation?.e2eeRequired
    val owner = chat.currentUserId
    var filters by remember(owner, protectedChat) { mutableStateOf(FindSpec()) }
    val spec = filters.copy(query = filters.query.trim(), author = filters.author.trim())
    val valid = spec.query.length >= 2 || spec.hasFilter
    var page by remember(spec, owner, protectedChat) { mutableStateOf(FindPage()) }
    var before by remember(spec, owner, protectedChat) { mutableStateOf<Long?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var busy by remember(spec, owner, protectedChat) { mutableStateOf(valid) }
    var error by remember(spec, owner, protectedChat) { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    if (pickDate) DisposableEffect(context) {
        val day = spec.day ?: LocalDate.now()
        val picker = android.app.DatePickerDialog(context, { _, y, m, d ->
            filters = filters.copy(day = LocalDate.of(y, m + 1, d))
        }, day.year, day.monthValue - 1, day.dayOfMonth)
        picker.setOnDismissListener { pickDate = false }
        picker.show()
        onDispose { picker.dismiss() }
    }
    LaunchedEffect(spec, before, retry, owner, protectedChat) {
        if (!valid) return@LaunchedEffect
        busy = true
        error = null
        try {
            if (before == null) delay(300)
            val result = viewModel.findMessages(spec, before)
            ensureActive()
            page = if (before == null || result.local) result else result.copy(
                items = (page.items + result.items).distinctBy { it.id },
                checked = page.checked + result.checked,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            error = "Поиск недоступен. Проверьте подключение и доступ к чату."
        } finally {
            busy = false
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 540.dp).fillMaxWidth().fillMaxHeight(.88f),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Поиск в чате", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("Закрыть") }
                }
                OutlinedTextField(filters.query, { filters = filters.copy(query = it.take(200)) },
                    Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(if (spec.kind in listOf(FindKind.FILES, FindKind.MEDIA, FindKind.AUDIO))
                        "Имя файла или подпись" else "Текст сообщения") })
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FindKind.entries.forEach { kind ->
                                FilterChip(selected = spec.kind == kind, label = { Text(kind.label) },
                                    onClick = { filters = filters.copy(kind = kind) })
                            }
                        }
                        OutlinedTextField(filters.author, { filters = filters.copy(author = it.take(128)) },
                            Modifier.fillMaxWidth(), label = { Text("Автор") }, singleLine = true)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { pickDate = true }) {
                                Text(spec.day?.format(searchDate) ?: "Выбрать дату")
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { filters = FindSpec() }) { Text("Сбросить") }
                        }
                        if (protectedChat == true || page.local) Text("Только в загруженных сообщениях этого устройства",
                            style = MaterialTheme.typography.bodySmall)
                        Text(when {
                            !valid -> "Введите хотя бы два символа или выберите фильтр"
                            busy -> "Ищем…"
                            error != null -> error.orEmpty()
                            page.items.isEmpty() && page.next != null -> "Совпадений пока нет. Можно проверить более ранние сообщения."
                            page.items.isEmpty() -> "Ничего не найдено"
                            else -> "Найдено сообщений: ${page.items.size}"
                        }, style = MaterialTheme.typography.labelLarge)
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    items(page.items, key = { it.id }) { message ->
                        HorizontalDivider()
                        Text(message.sender, style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                        if (message.text.isNotEmpty()) MatchedText(message.text, spec.query)
                        message.files.forEach { MatchedText(it.visibleName, spec.query) }
                        Text(message.time.atZone(ZoneId.systemDefault()).format(searchTime),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!busy && error != null) item {
                        TextButton(onClick = { retry++ }) { Text("Повторить") }
                    } else if (!busy && page.next != null) item {
                        OutlinedButton(onClick = { before = page.next }, modifier = Modifier.fillMaxWidth()) {
                            Text("Искать дальше")
                        }
                    }
                }
            }
        }
    }
}
