package com.mango.messenger.ui.conversation

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import coil3.compose.AsyncImage

data class SelectedAttachment(val uri: Uri, val name: String, val mime: String)
internal data class DraftComposer(val text: String, val files: List<SelectedAttachment>, val busy: Boolean)

@Composable
internal fun DraftAttachmentStrip(files: List<SelectedAttachment>, busy: Boolean, remove: (Uri) -> Unit) {
    if (files.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal=12.dp, vertical=6.dp)) {
        Text("Вложения · ${files.size} / 20", style=MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            items(files, key={it.uri.toString()}) { item ->
                Surface(shape=RoundedCornerShape(12.dp), color=MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Box(Modifier.size(96.dp,112.dp)) {
                        if(item.mime.startsWith("image/")) AsyncImage(item.uri,item.name,Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),contentScale=ContentScale.Crop)
                        else Text("Файл",Modifier.align(Alignment.Center))
                        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),color=MaterialTheme.colorScheme.surface.copy(alpha=.9f)) {
                            Text(item.name,Modifier.padding(4.dp),maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelSmall)
                        }
                        IconButton(onClick={remove(item.uri)},enabled=!busy,modifier=Modifier.align(Alignment.TopEnd).size(36.dp).semantics { contentDescription="Удалить вложение ${item.name}" }) {
                            Text("×",style=MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            }
        }
    }
}
