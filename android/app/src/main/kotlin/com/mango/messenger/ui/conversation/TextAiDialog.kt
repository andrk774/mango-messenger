package com.mango.messenger.ui.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mango.core.network.TextAiMessage
import com.mango.core.network.TextAiRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun TextAiDialog(request: suspend (TextAiRequest) -> String, action: String = "chat", messageId: String? = null,
    initialText: String = "", onApply: ((String) -> Unit)? = null, onClose: () -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(emptyList<TextAiMessage>()) }
    var tone by rememberSaveable(messageId) { mutableStateOf("polite") }
    var confirmClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val title = when (action) { "improve" -> "Улучшить черновик"; "reply" -> "Предложить ответ"; "translate" -> "Перевод сообщения"; else -> "Mango AI" }
    val scroll = rememberScrollState()
    LaunchedEffect(history.size, busy) { scroll.animateScrollTo(scroll.maxValue) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                    Text(title, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Закрыть") }
                }
                Text(when (action) {
                    "chat" -> "ИИ получает ваш вопрос и сообщения этого диалога. История хранится до закрытия экрана."
                    "improve" -> "ИИ получит только ваш черновик. Вы решаете, использовать ли результат."
                    else -> "ИИ получит только выбранное сообщение. Ответ можно проверить перед отправкой."
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (action == "reply") {
                        Text("Тон ответа", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((key, label) in listOf("polite" to "Вежливый", "creative" to "Творческий")) {
                                FilterChip(
                                    selected = tone == key, enabled = !busy,
                                    onClick = { if (tone != key) { tone = key; history = emptyList(); error = "" } },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                    if (action == "improve") OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) { Text("Ваш черновик", style = MaterialTheme.typography.labelLarge); Text(initialText) }
                    }
                    if (history.isEmpty() && action == "chat") {
                        Text("Чем помочь?", style = MaterialTheme.typography.headlineSmall)
                        listOf("Помоги сформулировать задачу", "Составь план на день", "Объясни простыми словами").forEach { sample ->
                            OutlinedButton(onClick = { draft = sample }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(sample) }
                        }
                    }
                    history.forEach { message ->
                        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = if (message.role == "user") MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(if (message.role == "user") "Вы" else "Mango AI", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                SelectionContainer { Text(message.content) }
                            }
                        }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                }
                if (action == "chat") OutlinedTextField(draft, { if (it.length <= 8192) draft = it }, Modifier.fillMaxWidth(), label = { Text("Ваш вопрос") }, enabled = !busy, maxLines = 4, shape = MaterialTheme.shapes.large)
                Button(enabled = !busy && (action != "chat" || draft.isNotBlank()), modifier = Modifier.fillMaxWidth(), onClick = {
                    busy = true; error = ""
                    val prompt = draft.trim()
                    scope.launch {
                        try {
                            var size = 0
                            val pairs = history.chunked(2).asReversed().take(10).takeWhile { pair ->
                                size += pair.sumOf { it.content.length }; pair.size == 2 && size <= 24000 && pair.all { it.content.length <= 12000 }
                            }.asReversed().flatten()
                            val id = UUID.randomUUID().toString()
                            val body = if (action == "improve") improveDraftRequest(id, initialText)
                                else TextAiRequest(id, action, prompt, messageId, if (action == "chat") pairs else emptyList(),
                                    tone = tone.takeIf { action == "reply" })
                            val result = request(body)
                            history = if (action == "chat") history + listOf(TextAiMessage("user", prompt), TextAiMessage("assistant", result)) else listOf(TextAiMessage("assistant", result))
                            draft = ""
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "ИИ недоступен. Попробуйте ещё раз." }
                        finally { busy = false }
                    }
                }) { Text(if (busy) "Готовим ответ…" else if (action == "chat") "Спросить" else if (history.isEmpty()) "Получить вариант" else "Другой вариант") }
                if (onApply != null && history.isNotEmpty() && action != "translate") OutlinedButton(enabled = !busy, onClick = { onApply(history.last().content) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (action == "improve") "Использовать этот текст" else "Добавить в черновик")
                }
                if (action == "chat" && history.isNotEmpty()) TextButton(enabled = !busy, onClick = { confirmClear = true }) { Text("Новый диалог") }
                if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Очистить диалог?") }, text = { Text("Сообщения будут удалены с этого экрана.") },
                    confirmButton = { TextButton(onClick = { history = emptyList(); confirmClear = false }) { Text("Очистить") } },
                    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } })
            }
        }
    }
}
