package com.mango.messenger.ui.conversation

import android.Manifest
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.foundation.Canvas
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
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
internal fun VoicePlayback(key:String,load:suspend()->File?,transcribe:(suspend()->String)?=null,durationMs:Long?=null,localSpeech:Boolean=false) {
    val colors=chatMessageColors()
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var player by remember(key) {mutableStateOf<MediaPlayer?>(null)}
    var loading by remember(key) {mutableStateOf(false)}
    var playing by remember(key) {mutableStateOf(false)}
    var duration by remember(key) {mutableIntStateOf((durationMs?:0).coerceIn(0,Int.MAX_VALUE.toLong()).toInt())}
    var position by remember(key) {mutableIntStateOf(0)}
    var error by remember(key) {mutableStateOf<String?>(null)}
    var alive by remember(key) {mutableStateOf(true)}
    var text by remember(key) {mutableStateOf<String?>(null)}
    var recognizing by remember(key) {mutableStateOf(false)}
    var confirmServer by remember(key) {mutableStateOf(false)}
    var transcriptVisible by remember(key) {mutableStateOf(false)}
    val progressState=remember(key,duration){SliderState(value=0f,trackRange=0f..duration.coerceAtLeast(1).toFloat())}
    SideEffect {progressState.value=position.toFloat().coerceIn(0f,duration.coerceAtLeast(1).toFloat())}
    fun release(){player?.release();player=null;playing=false;loading=false;position=0}
    DisposableEffect(key,lifecycle) {
        alive=true
        val observer=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_STOP){player?.let {if(playing)it.pause()};playing=false}}
        lifecycle.addObserver(observer)
        onDispose {alive=false;lifecycle.removeObserver(observer);release()}
    }
    LaunchedEffect(key,playing) {while(playing){position=player?.currentPosition?:0;delay(200)}}
    Column(Modifier.widthIn(min=230.dp,max=290.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilledIconButton(modifier=Modifier.size(48.dp),enabled=!loading,
                colors=IconButtonDefaults.filledIconButtonColors(containerColor=colors.accent,contentColor=colors.incoming),onClick={
                val current=player
                if(current!=null){if(playing)current.pause() else current.start();playing=!playing}
                else scope.launch {
                    loading=true;error=null
                    try {
                        val file=load() ?: throw IllegalStateException("Не удалось загрузить запись")
                        if(!alive)return@launch
                        val created=MediaPlayer();player=created
                        created.setDataSource(file.absolutePath)
                        created.setOnPreparedListener {if(alive&&player===it){duration=it.duration;loading=false;playing=true;it.start()}}
                        created.setOnCompletionListener {playing=false;position=0;it.seekTo(0)}
                        created.setOnErrorListener {_,_,_->error="Не удалось воспроизвести. Попробуйте снова";release();true}
                        created.prepareAsync()
                    }catch(e:CancellationException){release();throw e}
                    catch(_:Exception){release();error="Не удалось загрузить аудио"}
                }
            }) {
                if(loading) CircularProgressIndicator(Modifier.size(22.dp).semantics{contentDescription="Загрузка голосового сообщения"},color=colors.accent,strokeWidth=2.dp)
                else Icon(if(playing)Icons.Default.Pause else Icons.Default.PlayArrow,if(playing)"Приостановить голосовое" else "Слушать голосовое",Modifier.size(28.dp))
            }
            Column(Modifier.weight(1f)) {
                Slider(modifier=Modifier.fillMaxWidth().height(40.dp).semantics{contentDescription="Перемотка голосового сообщения"},
                    state=progressState,
                    onValueChange={position=it.toInt();player?.seekTo(position)},enabled=player!=null&&!loading,
                    thumb={},track={
                        // Decorative progress marks, not measured sound amplitudes.
                        Canvas(Modifier.fillMaxWidth().height(32.dp)) {
                            val progress=position.toFloat()/duration.coerceAtLeast(1)
                            val count=30;val step=size.width/count
                            repeat(count){i->
                                val fraction=(i+.5f)/count
                                val height=size.height*(.2f+.65f*kotlin.math.abs(kotlin.math.sin(i*.73)*kotlin.math.cos(i*.31)).toFloat())
                                val x=(i+.5f)*step
                                drawLine(if(fraction<=progress)colors.accent else colors.muted.copy(alpha=.42f),Offset(x,(size.height-height)/2),Offset(x,(size.height+height)/2),strokeWidth=minOf(3.dp.toPx(),step*.55f),cap=StrokeCap.Round)
                            }
                        }
                    })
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

