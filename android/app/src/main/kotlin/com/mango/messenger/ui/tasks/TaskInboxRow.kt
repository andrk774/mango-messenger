package com.mango.messenger.ui.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mango.core.designsystem.component.MangoAvatar
import com.mango.core.designsystem.component.label
import com.mango.core.model.*
import com.mango.messenger.ui.format.TimeFormatters

@Composable
internal fun TaskStatusButton(status: TaskStatus, onStatus: (TaskStatus) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val color = when (status) {
        TaskStatus.IN_PROGRESS -> MaterialTheme.colorScheme.tertiary
        TaskStatus.REVIEW -> MaterialTheme.colorScheme.secondary
        TaskStatus.DONE -> MaterialTheme.colorScheme.primary
        TaskStatus.CANCELLED -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.primary
    }
    Box {
        SuggestionChip(onClick = { menu = true }, label = { Text(status.label()) },
            icon = { Icon(if (status == TaskStatus.DONE) Icons.Outlined.CheckCircle else Icons.Outlined.ExpandMore, null, Modifier.size(16.dp)) },
            colors = SuggestionChipDefaults.suggestionChipColors(containerColor = color.copy(alpha = .10f), labelColor = color, iconContentColor = color), border = null)
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            TaskStatus.entries.forEach { target -> DropdownMenuItem(text = { Text(target.label()) },
                trailingIcon = { if (target == status) Icon(Icons.Outlined.Check, null) }, onClick = { menu = false; if (target != status) onStatus(target) }) }
        }
    }
}

@Composable
internal fun TaskInboxRow(task: Task, onClick: () -> Unit, onStatus: (TaskStatus) -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val assignee = task.assignees.firstOrNull()
            MangoAvatar(initials = (assignee?.displayName ?: task.title).take(1).uppercase(), seed = assignee?.id?.value ?: task.id.value, size = 44.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(task.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(task.conversationTitle ?: if (task.conversationId != null) "Задача в чате" else "Личная задача",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TaskStatusButton(task.status, onStatus)
                task.dueAt?.let { due -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Outlined.Schedule, null, Modifier.size(16.dp), tint = if (task.isOverdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(TimeFormatters.dueDate(due), style = MaterialTheme.typography.bodySmall,
                        color = if (task.isOverdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                } }
                task.remindAt?.let { Text("Напоминание: ${TimeFormatters.dueDate(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                if (task.assignees.isNotEmpty()) Text(task.assignees.joinToString { it.displayName }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                if (task.syncStatus != SyncStatus.SYNCED) Text(
                    if (task.syncStatus == SyncStatus.FAILED) "Не удалось синхронизировать" else "Ожидает синхронизации",
                    style = MaterialTheme.typography.labelSmall, color = if (task.syncStatus == SyncStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
