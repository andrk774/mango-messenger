package com.mango.messenger.ui.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatToolsSheet(
    aiAvailable: Boolean, canImprove: Boolean, canReply: Boolean,
    onImprove: () -> Unit, onReply: () -> Unit, onAssistant: () -> Unit,
    onTask: () -> Unit, onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Помощь в чате", style = MaterialTheme.typography.headlineSmall)
            Text("Ответы ИИ можно проверить перед отправкой", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
            ChatTool(Icons.Outlined.AutoAwesome, "Предложить ответ", "На последнее входящее сообщение", aiAvailable && canReply, onReply)
            ChatTool(Icons.Outlined.EditNote, "Улучшить черновик", "Исправить ошибки и сохранить смысл", aiAvailable && canImprove, onImprove)
            ChatTool(Icons.Outlined.ChatBubbleOutline, "Спросить ИИ", "Отдельный вопрос ассистенту", aiAvailable, onAssistant)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ChatTool(Icons.Outlined.AddTask, "Создать задачу", "Из черновика или с чистого листа", true, onTask)
            if (!aiAvailable) Text("ИИ сейчас недоступен. Попробуйте позже.", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChatTool(icon: ImageVector, title: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
        ListItem(headlineContent = { Text(title) }, supportingContent = { Text(description) },
            leadingContent = { Icon(icon, null, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) },
            colors = ListItemDefaults.colors(headlineColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline))
    }
}

@Composable
internal fun ChatTaskDialog(initial: String, chatTitle: String, create: suspend (String, String, Boolean) -> String,
                            onCreated: (String) -> Unit, onDismiss: () -> Unit) {
    var title by rememberSaveable { mutableStateOf(initial.lineSequence().firstOrNull().orEmpty().take(200)) }
    var description by rememberSaveable { mutableStateOf(initial.takeIf { it != title }.orEmpty()) }
    var shared by rememberSaveable { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("Новая задача") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(title, { title = it.take(200) }, label = { Text("Что нужно сделать?") }, enabled = !busy, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(description, { description = it.take(4000) }, label = { Text("Описание") }, enabled = !busy, modifier = Modifier.fillMaxWidth(), maxLines = 4)
                FilterChip(selected = shared, onClick = { shared = !shared }, enabled = !busy,
                    label = { Text(if (shared) "В чате «$chatTitle»" else "Только для меня") }, leadingIcon = { Icon(if (shared) Icons.Outlined.Group else Icons.Outlined.Person, null) })
                Text(if (shared) "Задача будет доступна участникам чата. Срок, напоминание и исполнителей можно выбрать в её карточке."
                    else "Личную задачу видите только вы. Черновик сообщения сохранится.", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = title.isNotBlank() && !busy, onClick = {
            busy = true; error = null
            scope.launch {
                try { onCreated(create(title.trim(), description.trim(), shared)) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "Не удалось сохранить задачу" }
                finally { busy = false }
            }
        }) { Text(if (busy) "Сохраняем…" else "Создать") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Отмена") } })
}
