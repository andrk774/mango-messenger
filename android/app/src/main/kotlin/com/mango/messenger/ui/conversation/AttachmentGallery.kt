package com.mango.messenger.ui.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.mango.core.model.Attachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal fun Attachment.isGifAttachment() =
    mimeType.substringBefore(';').trim().equals("image/gif", true) || fileName.endsWith(".gif", true)

@Composable
internal fun AttachmentViewer(attachment: Attachment, gallery: List<Attachment>, caption: String,
    load: suspend (Attachment) -> File?, select: (Attachment) -> Unit,
    openExternal: (Attachment) -> Unit, close: () -> Unit) {
    if (!attachment.mimeType.startsWith("image/")) {
        SingleAttachmentViewer(attachment, gallery, caption, load, select, openExternal, close)
        return
    }
    val photos = gallery.ifEmpty { listOf(attachment) }
    val pager = rememberPagerState(initialPage = photos.indexOfFirst { it.id == attachment.id }.coerceAtLeast(0)) { photos.size }
    var zoomed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val current = photos[pager.currentPage.coerceIn(photos.indices)]
    val context = LocalContext.current
    var saveAttachmentId by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("image/*")) { uri ->
        val selectedId = saveAttachmentId; saveAttachmentId = null
        if (uri != null && selectedId != null) scope.launch {
            saving = true
            try {
                val selected = photos.firstOrNull { it.id.value == selectedId }
                    ?: error("Attachment no longer available")
                val source = load(selected) ?: error("Attachment unavailable")
                withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openOutputStream(uri)).use { out -> source.inputStream().use { it.copyTo(out) } } }
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { saveError = "Не удалось сохранить фотографию" }
            finally { saving = false }
        }
    }
    LaunchedEffect(pager.settledPage) { zoomed = false; select(photos[pager.settledPage]) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF17191C), contentColor = Color.White) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(current.fileName, Modifier.weight(1f), maxLines = 2)
                    TextButton(onClick = close) { Text("Закрыть") }
                }
                HorizontalPager(pager, key = { photos[it].id.value }, userScrollEnabled = !zoomed, modifier = Modifier.weight(1f).fillMaxWidth()) { index ->
                    GalleryImage(photos[index], load, active = index == pager.currentPage, onZoom = { if (index == pager.currentPage) zoomed = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = pager.currentPage > 0, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) { Text("Предыдущее") }
                    Text("${pager.currentPage + 1} / ${photos.size}", Modifier.padding(12.dp))
                    TextButton(enabled = pager.currentPage + 1 < photos.size, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) { Text("Следующее") }
                }
                if (caption.isNotBlank()) Text(caption, Modifier.padding(horizontal = 16.dp), maxLines = 3)
                saveError?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(enabled = !saving, onClick = { scope.launch {
                        saving = true; saveError = null
                        try { if (load(current) != null) { saveAttachmentId = current.id.value; save.launch(current.fileName) } else saveError = "Не удалось загрузить фотографию" }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { saveError = "Не удалось загрузить фотографию" }
                        finally { saving = false }
                    } }) { Text("Сохранить") }
                    TextButton(onClick = { openExternal(current) }) { Text("Открыть в…") }
                }
            }
        }
    }
}

@Composable
private fun GalleryImage(attachment: Attachment, load: suspend (Attachment) -> File?, active: Boolean, onZoom: (Boolean) -> Unit) {
    var retry by remember(attachment.id) { mutableIntStateOf(0) }
    var file by remember(attachment.id) { mutableStateOf<File?>(null) }
    var error by remember(attachment.id) { mutableStateOf(false) }
    var scale by rememberSaveable(attachment.id.value) { mutableFloatStateOf(1f) }
    var offset by remember(attachment.id) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun reset() { scale = 1f; offset = Offset.Zero; onZoom(false) }
    LaunchedEffect(active) { if (!active) reset() else onZoom(scale > 1f) }
    LaunchedEffect(attachment.id, retry, active) {
        if (!active || file != null) return@LaunchedEffect
        error = false
        try { val loaded = load(attachment); currentCoroutineContext().ensureActive(); file = loaded; error = loaded == null }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
    }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        val x = (size.width * (scale - 1f) / 2).coerceAtLeast(0f)
        val y = (size.height * (scale - 1f) / 2).coerceAtLeast(0f)
        offset = Offset((offset.x + pan.x).coerceIn(-x, x), (offset.y + pan.y).coerceIn(-y, y))
        onZoom(scale > 1f)
    }
    Box(Modifier.fillMaxSize().clipToBounds().background(Color.Black).onSizeChanged { size = it; offset = Offset.Zero }, contentAlignment = Alignment.Center) {
        val imageModifier = Modifier.fillMaxSize().transformable(transform, canPan = { scale > 1f })
            .pointerInput(attachment.id) { detectTapGestures(onDoubleTap = { if (scale > 1f) reset() else { scale = 2.5f; onZoom(true) } }) }
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
        when {
            error -> TextButton(onClick = { file = null; retry++ }) { Text("Не удалось открыть фото. Повторить") }
            file == null -> CircularProgressIndicator()
            attachment.isGifAttachment() -> {
                val source = requireNotNull(file)
                LiveGif(source, imageModifier, load = { source.inputStream().use { it.readLiveBytes() } }) {
                    Text("Предпросмотр GIF недоступен", color = Color.White)
                }
            }
            else -> AsyncImage(file, attachment.fileName, imageModifier,
                contentScale = ContentScale.Fit, onError = { error = true })
        }
        if (scale > 1f) TextButton(onClick = { reset() }, modifier = Modifier.align(Alignment.TopEnd)) { Text("Сбросить масштаб") }
    }
}
