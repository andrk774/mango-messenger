package com.mango.messenger.ui.conversation

import android.Manifest
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.setProgress
import com.linc.audiowaveform.AudioWaveform
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.material3.Slider
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
internal fun VoiceComposer(onSend: suspend (android.net.Uri) -> Boolean, showRecordButton: Boolean = true, leading: @Composable RowScope.() -> Unit = {}) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val send by rememberUpdatedState(onSend)
    val recorder=remember { ChatNoteRecorder(context,scope) { uri ->
        check(send(uri)) { "Не удалось сохранить сообщение в очередь" }
    } }
    var videoMode by remember { mutableStateOf(false) }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        recorder.notice(if(result.values.all {it}) "Разрешения получены. Удерживайте кнопку для записи." else "Разрешите микрофон и камеру для записи.")
    }
    fun begin() {
        val required=if(videoMode)arrayOf(Manifest.permission.RECORD_AUDIO,Manifest.permission.CAMERA)else arrayOf(Manifest.permission.RECORD_AUDIO)
        if(required.all {ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED})recorder.begin(videoMode)
        else permissions.launch(required)
    }
    Column {
        ChatNoteStatus(recorder)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            leading()
            if(showRecordButton||recorder.active||recorder.sending||recorder.retry) ChatRecordButton(
                recorder,videoMode,showRecordButton&&!recorder.sending&&!recorder.retry,
                onMode={if(!recorder.active)videoMode=!videoMode},onStart={begin()})
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun VoicePlayback(key:String,load:suspend()->File?,transcribe:(suspend()->String)?=null,durationMs:Long?=null,localSpeech:Boolean=false,
    queue: VoiceQueue = rememberVoiceQueue(), autoDownload: Boolean = false, cached: String? = null) {
    val colors=chatMessageColors()
    val scope=rememberCoroutineScope()
    val active = queue.active == key
    val loading = active && queue.loading
    val playing = active && queue.playing
    val duration = if (active && queue.duration > 0) queue.duration
        else (durationMs ?: 0).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    val position = if (active) queue.position else 0
    val progress = (position.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
    val current = if (active) queue.file else null
    var peaks by remember(key) { mutableStateOf(emptyList<Int>()) }
    LaunchedEffect(key, current, autoDownload, cached) {
        if (peaks.isNotEmpty()) return@LaunchedEffect
        try {
            val file = current ?: cached?.let { File(it).takeIf(File::isFile) }
                ?: if (autoDownload) load() else null
            if (file != null) peaks = queue.peaks(key, file)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Preview is optional. Play always allows an explicit retry. */ }
    }
    var error by remember(key) {mutableStateOf<String?>(null)}
    var text by remember(key) {mutableStateOf<String?>(null)}
    var recognizing by remember(key) {mutableStateOf(false)}
    var confirmServer by remember(key) {mutableStateOf(false)}
    var transcriptVisible by remember(key) {mutableStateOf(false)}
    Column(Modifier.widthIn(min=230.dp,max=290.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilledIconButton(modifier=Modifier.size(48.dp),enabled=!loading,
                colors=IconButtonDefaults.filledIconButtonColors(containerColor=colors.accent,contentColor=colors.incoming),onClick={
                queue.toggle(key, load)
            }) {
                if(loading) CircularProgressIndicator(Modifier.size(22.dp).semantics{contentDescription="Загрузка голосового сообщения"},color=colors.accent,strokeWidth=2.dp)
                else Icon(if(playing)Icons.Default.Pause else Icons.Default.PlayArrow,if(playing)"Приостановить голосовое" else "Слушать голосовое",Modifier.size(28.dp))
            }
            Column(Modifier.weight(1f)) {
                val seek = Modifier.fillMaxWidth().semantics {
                    contentDescription = "Перемотка голосового сообщения"
                    if (active && duration > 0) setProgress { queue.seek(it); true }
                }
                if (peaks.distinct().size >= 2) {
                    AudioWaveform(
                        modifier = seek, amplitudes = peaks, progress = progress,
                        waveformBrush = SolidColor(colors.muted.copy(alpha = .5f)),
                        progressBrush = SolidColor(colors.accent), spikeWidth = 2.dp, spikePadding = 2.dp,
                        onProgressChange = { if (active) queue.seek(it) },
                    )
                } else {
                    Slider(value = progress, onValueChange = queue::seek, enabled = active && !loading,
                        modifier = seek.height(40.dp))
                }
                Text(if(loading)"Загрузка…" else if(position>0||playing)"${voiceTime(position)} / ${voiceTime(duration)}" else if(duration>0)voiceTime(duration) else "Голосовое",fontSize=12.sp,color=colors.muted)
            }
            if(transcribe!=null)IconButton(modifier=Modifier.size(48.dp),enabled=!recognizing,onClick={
                if(text!=null){transcriptVisible=!transcriptVisible}
                else confirmServer = true
            }) {
                if(recognizing)CircularProgressIndicator(Modifier.size(20.dp).semantics{contentDescription="Распознаём речь"},color=colors.accent,strokeWidth=2.dp)
                else Text("Aa",fontSize=18.sp,color=colors.accent,modifier=Modifier.semantics{contentDescription=if(transcriptVisible)"Скрыть расшифровку" else "Серверная расшифровка"})
            }
        }
        if (active) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = queue::cycleSpeed) {
                    Text(when (queue.speed) { 1.5f -> "1,5×"; 2f -> "2×"; else -> "1×" })
                }
                TextButton(onClick = queue::toggleSilence, modifier = Modifier.weight(1f)) {
                    Text(if (queue.skipSilence) "Вернуть паузы" else "Пропускать паузы")
                }
                IconButton(onClick = queue::clear) { Icon(Icons.Default.Stop, "Остановить и очистить очередь") }
            }
            if (queue.pending.isNotEmpty()) Text("Далее в очереди · " + queue.pending.size, color = colors.muted)
            queue.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } else if (queue.active != null) {
            TextButton(onClick = { queue.enqueue(key, load) }) {
                Text(if (key in queue.pending) "Убрать из очереди" else "В очередь")
            }
        }
        if (confirmServer && transcribe != null) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmServer = false },
                title = { Text("Расшифровать на сервере?") },
                text = { Text("Сервис распознавания Messenger обработает запись и сохранит текст на сервере.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmServer = false
                        scope.launch {
                            recognizing = true
                            error = null
                            try {
                                text = transcribe().ifBlank { "Речь не обнаружена" }
                                transcriptVisible = true
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { error = e.message ?: "Расшифровка недоступна" }
                            finally { recognizing = false }
                        }
                    }) { Text("На сервере") }
                },
                dismissButton = { TextButton(onClick = { confirmServer = false }) { Text("Отмена") } },
            )
        }
        if (localSpeech) LocalVoiceAction(key) {
            val file = checkNotNull(load())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                require(file.length() in 1L..RussianSpeech.MAX_AUDIO.toLong())
                file.readBytes()
            }
        }
        if(transcriptVisible)text?.let {SelectionContainer {Text(it,Modifier.padding(top=8.dp),style=MaterialTheme.typography.bodyMedium,color=colors.ink)};Text("Серверная расшифровка",style=MaterialTheme.typography.labelSmall,color=colors.muted)}
        error?.let {Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
    }
}

internal fun voiceTime(milliseconds:Int):String {
    val seconds=milliseconds.coerceAtLeast(0)/1000
    return "%d:%02d".format(java.util.Locale.ROOT,seconds/60,seconds%60)
}

