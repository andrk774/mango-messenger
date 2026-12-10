package com.mango.messenger.ui.conversation

import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private data class NoteColors(val bottom:Color,val ink:Color,val accent:Color,val muted:Color,val glass:Color)
@Composable private fun noteColors()=MaterialTheme.colorScheme.let { NoteColors(it.surface,it.onSurface,it.primary,it.onSurfaceVariant,it.surfaceContainerHigh) }

@Composable
internal fun ChatNoteStatus(state: ChatNoteRecorder) {
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(state, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) state.cancel() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); state.cancel() }
    }
    val colors = noteColors()
    androidx.activity.compose.BackHandler(state.active || state.retry) { state.cancel() }
    if (state.active || state.error.isNotEmpty() || state.sending || state.retry) {
        Surface(color = colors.bottom, shape = RoundedCornerShape(22.dp), modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.active && state.video) ChatVideoCapture(state)
                if (state.active) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.FiberManualRecord, null, tint = Color(0xFFE75B6B), modifier = Modifier.size(14.dp))
                        Text("${state.seconds / 60}:${(state.seconds % 60).toString().padStart(2, '0')}", color = colors.ink)
                        if (!state.video) NoteWave(state.levels, 1f, colors.accent, Modifier.weight(1f).height(32.dp))
                        else Text(if (state.recording) "Запись видео" else "Подготовка камеры…", color = colors.ink)
                    }
                    Text("← Сдвиньте влево, чтобы отменить", style = MaterialTheme.typography.bodySmall, color = colors.muted,
                        modifier = Modifier.padding(top = 6.dp))
                    Row {
                        TextButton(onClick = { state.cancel() }) { Text("Отменить") }
                        TextButton(onClick = { state.end(true) }, enabled = state.recording) { Text("Отправить") }
                    }
                }
                if (state.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.error.isNotEmpty()) Text(state.error, color = colors.ink, style = MaterialTheme.typography.bodySmall)
                if (state.retry) Row {
                    TextButton(onClick = { state.cancel() }) { Text("Удалить запись") }
                    TextButton(onClick = { state.sendSaved() }) { Text("Повторить отправку") }
                }
            }
        }
    }
}

@Composable
internal fun ChatRecordButton(
    state: ChatNoteRecorder, video: Boolean, enabled: Boolean,
    onMode: () -> Unit, onStart: () -> Unit,
) {
    val colors = noteColors()
    val start by rememberUpdatedState(onStart)
    val mode by rememberUpdatedState(onMode)
    val canRecord by rememberUpdatedState(enabled)
    val threshold = with(LocalDensity.current) { 80.dp.toPx() }
    Surface(color = if (state.active) colors.accent else colors.glass,
        contentColor = if (state.active) colors.bottom else colors.ink, shape = CircleShape,
        modifier = Modifier.size(48.dp)
            .semantics {
                role = Role.Button
                contentDescription = if (video) "Видеосообщение" else "Голосовое сообщение"
                stateDescription = if (state.active) "Идёт запись" else "Нажмите для смены режима, удерживайте для записи"
                if (!enabled) disabled()
                onClick("Переключить голос и видео") { if (enabled) mode(); enabled }
                onLongClick("Начать запись") { if (enabled) start(); enabled }
            }
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!canRecord) return@awaitEachGesture
                    down.consume()
                    val pressed = awaitLongPressOrCancellation(down.id)
                    if (pressed == null) {
                        if (currentEvent.changes.none { it.pressed }) mode()
                        return@awaitEachGesture
                    }
                    start()
                    var released = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // Android delivers a cancelled stream as consumed up changes.
                            // Losing focus (Home, permission dialog, another window) must never send.
                            if (change.isConsumed) break
                            if (change.position.x - down.position.x < -threshold) {
                                state.cancel(); state.notice("Запись отменена"); change.consume(); released = true; break
                            }
                            change.consume()
                            if (!change.pressed) { state.end(true); released = true; break }
                        }
                    } finally { if (!released) state.cancel() }
                }
            }) {
        Box(contentAlignment = Alignment.Center) {
            Icon(if (state.active) Icons.AutoMirrored.Filled.Send else if (video) Icons.Default.Videocam else Icons.Default.Mic, null)
        }
    }
}

@Composable
private fun ChatVideoCapture(state: ChatNoteRecorder) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var preview by remember { mutableStateOf<PreviewView?>(null) }
    DisposableEffect(preview, state) {
        var disposed = false
        var provider: ProcessCameraProvider? = null
        var view: Preview? = null
        var video: VideoCapture<Recorder>? = null
        if (preview != null) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                if (!disposed && state.active) try {
                    val camera = future.get(); provider = camera
                    view = Preview.Builder().build().also { it.setSurfaceProvider(preview!!.surfaceProvider) }
                    val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.SD, FallbackStrategy.higherQualityOrLowerThan(Quality.SD))).build()
                    video = VideoCapture.withOutput(recorder)
                    val lens = if (camera.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                    camera.bindToLifecycle(lifecycle, lens, view!!, video!!)
                    state.startVideo(recorder)
                } catch (_: Exception) { state.cancel(); state.notice("Камера недоступна. Проверьте разрешения и повторите запись.") }
            }, ContextCompat.getMainExecutor(context))
        }
        onDispose { disposed = true; view?.let { provider?.unbind(it) }; video?.let { provider?.unbind(it) } }
    }
    AndroidView(factory = { PreviewView(it).also { v ->
        v.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        v.scaleType = PreviewView.ScaleType.FILL_CENTER; preview = v
    } }, modifier = Modifier.padding(bottom = 12.dp).size(220.dp).clip(CircleShape))
}

@Composable
internal fun NoteWave(levels: List<Float>, progress: Float, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val count = 48; val step = size.width / count
        repeat(count) { index ->
            val level = if (levels.isEmpty()) 0f else levels[(index * levels.size / count).coerceAtMost(levels.lastIndex)]
            val height = (0.12f + level.coerceIn(0f, 1f) * 0.88f) * size.height
            val x = step * (index + 0.5f)
            drawLine(if (index.toFloat() / count <= progress) color else color.copy(alpha = 0.3f),
                Offset(x, (size.height - height) / 2), Offset(x, (size.height + height) / 2),
                strokeWidth = step * 0.45f, cap = StrokeCap.Round)
        }
    }
}
