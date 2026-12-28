package com.mango.messenger.ui.conversation

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import coil3.compose.AsyncImage
import com.mango.messenger.ui.format.FileSizeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SelectedAttachment(val uri: Uri, val name: String, val mime: String, val size: Long? = null)
internal data class DraftComposer(val text: String, val files: List<SelectedAttachment>, val busy: Boolean)

@Composable
internal fun DraftAttachmentStrip(files: List<SelectedAttachment>, busy: Boolean, remove: (Uri) -> Unit) {
    if (files.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text("Вложения · ${files.size} / 20", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(files, key = { _, item -> item.uri.toString() }) { index, item ->
                DraftAttachmentCard(item, index + 1, busy) { remove(item.uri) }
            }
        }
    }
}

@Composable
private fun DraftAttachmentCard(item: SelectedAttachment, number: Int, busy: Boolean, remove: () -> Unit) {
    val context = LocalContext.current
    var retry by remember(item.uri) { mutableIntStateOf(0) }
    val metadata by produceState<AttachmentThumbnail?>(null, item.uri, retry) {
        value = withContext(Dispatchers.IO) { AttachmentThumbnails.load(context, item) }
    }
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.width(128.dp)) {
            Box(Modifier.size(128.dp, 96.dp)) {
                when {
                    item.mime.startsWith("image/") -> AsyncImage(item.uri, item.name, Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                    metadata?.bitmap != null -> Image(metadata!!.bitmap!!.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else -> Text(attachmentTypeLabel(item.mime, item.name), Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelLarge)
                }
                Surface(Modifier.align(Alignment.TopStart).padding(4.dp), shape = RoundedCornerShape(8.dp)) {
                    Text(number.toString(), Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
                if (item.mime.startsWith("video/")) Surface(Modifier.align(Alignment.BottomStart).padding(4.dp)) {
                    Text("▶ ${metadata?.durationMs?.let { "${it / 60000}:${(it / 1000 % 60).toString().padStart(2, '0')}" }.orEmpty()}", Modifier.padding(3.dp))
                }
                IconButton(onClick = remove, enabled = !busy, modifier = Modifier.align(Alignment.TopEnd).size(36.dp).semantics { contentDescription = "Удалить вложение ${item.name}" }) { Text("×", style = MaterialTheme.typography.titleLarge) }
            }
            Text(item.name, Modifier.padding(horizontal = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
            Text(item.size?.let(FileSizeFormatter::format) ?: attachmentTypeLabel(item.mime, item.name), Modifier.padding(horizontal = 6.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
            if (metadata?.failed == true) TextButton(onClick = { retry++ }, contentPadding = PaddingValues(4.dp)) { Text("Повторить миниатюру", style = MaterialTheme.typography.labelSmall) }
        }
    }
}

internal fun attachmentTypeLabel(mime: String, name: String): String = when {
    mime.startsWith("video/") -> "Видео"
    mime.startsWith("audio/") -> "Аудио"
    mime == "application/pdf" || name.endsWith(".pdf", true) -> "PDF"
    else -> name.substringAfterLast('.', "Файл").uppercase().take(8)
}
