package com.mango.messenger.ui.conversation

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mango.core.designsystem.theme.MangoTheme
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoTrack
import io.livekit.android.util.flow

class CallActivity : ComponentActivity() {
    private var service by mutableStateOf<CallService?>(null)
    private var notice by mutableStateOf("")
    private var bound = false
    private var quality by mutableIntStateOf(720)
    private var pendingCamera: Room? = null
    private var pendingScreen: Room? = null
    private val chat get() = intent.getStringExtra("conversationId")
    private val video get() = intent.getBooleanExtra("video", false)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as CallService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            notice = "Звонок прерван"
        }
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private val joinPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(Manifest.permission.RECORD_AUDIO) && (!video || granted(Manifest.permission.CAMERA))) join()
        else notice = if (video) "Разрешите микрофон и камеру для видеозвонка." else "Разрешите микрофон для звонка."
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val target = pendingCamera
        pendingCamera = null
        if (allowed && target != null && target === service?.room) service?.camera(true)
        else if (!allowed) notice = "Нет доступа к камере"
    }
    private val screenPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = pendingScreen
        pendingScreen = null
        val data = result.data
        if (target != null && target === service?.room && result.resultCode == RESULT_OK && data != null) {
            service?.share(data)
        }
    }

    private fun requestJoin() {
        if (service?.conversation != null || chat == null) return
        val required = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (video) required.add(Manifest.permission.CAMERA)
        if (required.all(::granted)) join() else joinPermissions.launch(required.toTypedArray())
    }

    private fun join() {
        val id = chat ?: return
        if (service?.conversation != null) return
        notice = ""
        try {
            ContextCompat.startForegroundService(this, Intent(this, CallService::class.java)
                .setAction(CallService.JOIN).putExtra("conversationId", id)
                .putExtra("video", video).putExtra("height", quality))
        } catch (_: Exception) { notice = "Не удалось запустить службу звонков" }
    }

    private fun requestCamera(room: Room) {
        notice = ""
        if (granted(Manifest.permission.CAMERA)) service?.camera(true)
        else {
            pendingCamera = room
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun requestScreen(room: Room) {
        notice = ""
        try {
            pendingScreen = room
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenPermission.launch(manager.createScreenCaptureIntent())
        } catch (_: Exception) {
            pendingScreen = null
            notice = "Показ экрана недоступен на этом устройстве"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bound = bindService(Intent(this, CallService::class.java), connection, BIND_AUTO_CREATE)
        if (!bound) notice = "Служба звонков недоступна"
        val accepted = savedInstanceState == null && intent.getBooleanExtra("autoJoin", false)
        setContent {
            MangoTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val call = service
                        LaunchedEffect(call) { if (accepted && call != null) requestJoin() }
                        if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.error)
                        when {
                            call == null -> {
                                if (bound) CircularProgressIndicator()
                                TextButton(onClick = { finish() }) { Text("Назад") }
                            }
                            call.conversation == null -> JoinPanel(call)
                            else -> {
                                if (chat != null && call.conversation != chat) {
                                    Text("Уже идёт звонок в другом чате. Сначала завершите его.")
                                }
                                if (call.status.isNotBlank()) Text(call.status)
                                val room = call.room
                                if (room != null) {
                                    CallParticipants(room, Modifier.weight(1f))
                                    CallControls(call, room, ::requestCamera, ::requestScreen)
                                } else Spacer(Modifier.weight(1f))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    TextButton(onClick = { finish() }) { Text("Свернуть") }
                                    Button(onClick = { call.hangUp(); finish() },
                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                                        Icon(Icons.Default.CallEnd, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Завершить")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun JoinPanel(call: CallService) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (video) "Видеозвонок" else "Аудиозвонок", style = MaterialTheme.typography.headlineMedium)
            if (call.status.isNotBlank()) Text(call.status)
            if (chat != null) {
                Text(if (video) "При входе включатся микрофон и камера." else "При входе включится только микрофон.")
                Text("При сворачивании звонок продолжается. Завершить его можно из уведомления или на этом экране.")
                if (video) {
                    Text("Качество камеры", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(360, 720, 1080).forEach { height ->
                            FilterChip(selected = quality == height, onClick = { quality = height }, label = { Text("${height}p") })
                        }
                    }
                }
                Button(onClick = ::requestJoin) { Text("Подключиться") }
            }
            TextButton(onClick = { finish() }) { Text("Назад") }
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        service = null
        super.onDestroy()
    }
}

@Composable
private fun CallControls(call: CallService, room: Room, camera: (Room) -> Unit, share: (Room) -> Unit) {
    val local = room.localParticipant
    val mic by local::isMicrophoneEnabled.flow.collectAsStateWithLifecycle()
    val video by local::isCameraEnabled.flow.collectAsStateWithLifecycle()
    val screen by local::isScreenShareEnabled.flow.collectAsStateWithLifecycle()
    val state by room::state.flow.collectAsStateWithLifecycle()
    val enabled = !call.busy && state == Room.State.CONNECTED
    var confirm by remember(room) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(enabled = enabled, onClick = { call.microphone(!mic) }) {
            Icon(if (mic) Icons.Default.Mic else Icons.Default.MicOff, if (mic) "Выключить микрофон" else "Включить микрофон")
        }
        FilledTonalIconButton(enabled = enabled, onClick = { if (video) call.camera(false) else camera(room) }) {
            Icon(if (video) Icons.Default.Videocam else Icons.Default.VideocamOff, if (video) "Выключить камеру" else "Включить камеру")
        }
        if (video) IconButton(enabled = enabled, onClick = call::flipCamera) {
            Icon(Icons.Default.Cameraswitch, "Переключить камеру")
        }
        TextButton(enabled = enabled, onClick = { if (screen) call.share(null) else confirm = true }) {
            Text(if (screen) "Остановить показ" else "Показать экран")
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Показать экран участникам?") },
        text = { Text("Если выбрать весь экран, участники могут видеть уведомления и другие приложения. Звук устройства не передаётся. Микрофон управляется отдельно.") },
        confirmButton = { Button(onClick = { confirm = false; share(room) }) { Text("Выбрать экран") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } })
}

@Composable
private fun CallParticipants(room: Room, modifier: Modifier) {
    val others by room::remoteParticipants.flow.collectAsStateWithLifecycle()
    LazyColumn(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (others.isEmpty()) item { Text("Ждём участников…") }
        items(others.values.toList(), key = { it.sid.value }) { participant ->
            ParticipantTile(room, participant)
        }
        item { ParticipantTile(room, room.localParticipant) }
    }
}

@Composable
private fun ParticipantTile(room: Room, participant: Participant) {
    val local = participant === room.localParticipant
    val mic by participant::isMicrophoneEnabled.flow.collectAsStateWithLifecycle()
    val videos by participant::videoTrackPublications.flow.collectAsStateWithLifecycle()
    val name by participant::name.flow.collectAsStateWithLifecycle()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text((if (local) "Вы" else name ?: "Участник") + if (mic) "" else " · Без микрофона")
            videos.forEach { (publication, track) ->
                val muted by publication::muted.flow.collectAsStateWithLifecycle()
                val screen = publication.source == Track.Source.SCREEN_SHARE
                if (screen) Text(if (local) "Вы показываете экран" else "Показ экрана")
                if (track is VideoTrack && !muted && !(screen && local)) {
                    key(track) { CallVideo(room, track) }
                }
            }
        }
    }
}

@Composable
private fun CallVideo(room: Room, track: VideoTrack) {
    val context = LocalContext.current
    val view = remember(context, track) { TextureViewRenderer(context) }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9))
    DisposableEffect(view, room, track) {
        room.initVideoRenderer(view)
        track.addRenderer(view)
        onDispose {
            track.removeRenderer(view)
            view.release()
        }
    }
}
