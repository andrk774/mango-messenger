package com.mango.messenger.ui.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Only opens system pickers; no access to the whole media library is requested. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AttachmentPickerSheet(
    selectedCount: Int,
    onMedia: () -> Unit,
    onFile: () -> Unit,
    onTools: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val canAdd = selectedCount < 20
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = colors.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Добавить вложения", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() })
                    Text("До 20 файлов одним сообщением", style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, "Закрыть вложения")
                }
            }
            Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (canAdd) "Выбрано файлов" else "Лимит вложений достигнут",
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant)
                    Text("$selectedCount / 20", style = MaterialTheme.typography.titleSmall,
                        color = colors.primary)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AttachmentActionCard("Фото и видео", "Галерея с миниатюрами", Icons.Outlined.PhotoLibrary,
                    colors.primaryContainer, colors.onPrimaryContainer, canAdd, onMedia, Modifier.weight(1f))
                AttachmentActionCard("Файлы", "Документы и аудио", Icons.AutoMirrored.Outlined.InsertDriveFile,
                    colors.tertiaryContainer, colors.onTertiaryContainer, canAdd, onFile, Modifier.weight(1f))
            }
            if (!canAdd) Text("Чтобы добавить другой файл, закройте панель и удалите одно из выбранных вложений.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Surface(onClick = onTools, shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = colors.primary, modifier = Modifier.size(24.dp))
                    Text("Задача и помощь ИИ", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun AttachmentActionCard(
    title: String, subtitle: String, icon: ImageVector,
    background: Color, foreground: Color, enabled: Boolean, onClick: () -> Unit, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, modifier = modifier,
        shape = RoundedCornerShape(22.dp), color = colors.surfaceContainerLow) {
        Column(Modifier.heightIn(min = 152.dp).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = RoundedCornerShape(16.dp), color = if (enabled) background else colors.surfaceContainerHigh) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = if (enabled) foreground else colors.onSurfaceVariant, modifier = Modifier.size(26.dp))
                }
            }
            Text(title, style = MaterialTheme.typography.titleSmall,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
