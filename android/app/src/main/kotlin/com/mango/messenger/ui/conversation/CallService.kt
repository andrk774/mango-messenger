package com.mango.messenger.ui.conversation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mango.core.common.Outcome
import com.mango.core.network.AccountFeaturesRemote
import com.mango.core.network.CallGrantDto
import com.mango.core.network.auth.SessionManager
import com.mango.messenger.R
import dagger.hilt.android.AndroidEntryPoint
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoPreset169
import io.livekit.android.room.track.screencapture.ScreenCaptureParams
import kotlinx.coroutines.*
import livekit.org.webrtc.PeerConnection
import java.net.URI
import javax.inject.Inject

/** The grant stays in memory. Fail closed if a relay-only call has no usable TURN server. */
internal fun checkCallGrant(grant: CallGrantDto) {
    val uri = URI(grant.url)
    require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null)
    require(uri.path in listOf("", "/") && grant.token.isNotBlank())
    require(uri.scheme == "wss" || (uri.scheme == "ws" && uri.host in listOf("localhost", "127.0.0.1", "[::1]")))
    if (grant.relayOnly) require(grant.iceServers.any { server ->
        server.urls.any { it.matches(Regex("(?i)turns?:[^\\s/]+")) }
    })
}

private fun connectOptions(grant: CallGrantDto): ConnectOptions {
    checkCallGrant(grant)
    val servers = grant.iceServers.flatMap { server ->
        server.urls.map { url ->
            PeerConnection.IceServer.builder(url)
                .setUsername(server.username)
                .setPassword(server.credential)
                .createIceServer()
        }
    }
    val config = PeerConnection.RTCConfiguration(servers).apply {
        if (grant.relayOnly) iceTransportsType = PeerConnection.IceTransportsType.RELAY
    }
    return ConnectOptions(rtcConfig = config)
}

/** The service owns the call, including during Activity recreation or when Home is pressed. */
@AndroidEntryPoint
class CallService : Service() {
    @Inject lateinit var account: AccountFeaturesRemote
    @Inject lateinit var session: SessionManager

    inner class LocalBinder : Binder() { val service get() = this@CallService }
    override fun onBind(intent: Intent) = LocalBinder()

    private var callScope: CoroutineScope? = null
    var conversation by mutableStateOf<String?>(null)
        private set
    var room by mutableStateOf<Room?>(null)
        private set
    var status by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set

    override fun onCreate() {
        super.onCreate()
        checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(CHANNEL, "Текущие звонки", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun notification(screen: Boolean = false): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, CallService::class.java)
            .setAction(if (screen) STOP_SHARE else END), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (screen) "Вы показываете экран" else "Звонок в Mango")
            .setContentText("Нажмите, чтобы вернуться к звонку")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, if (screen) "Остановить показ" else "Завершить", stop)
            .build()
    }

    private fun foreground(camera: Boolean) {
        val flags = if (Build.VERSION.SDK_INT >= 30) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                (if (camera) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0)
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION, notification(), flags)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            END -> hangUp()
            STOP_SHARE -> if (room != null) share(null) else hangUp()
            JOIN -> if (conversation == null) {
                val id = intent.getStringExtra("conversationId")
                if (id.isNullOrBlank()) hangUp()
                else startCall(id, intent.getBooleanExtra("video", false), intent.getIntExtra("height", 720))
            }
        }
        return START_NOT_STICKY
    }

    private fun startCall(id: String, video: Boolean, height: Int) {
        try { foreground(video) }
        catch (_: Exception) { hangUp("Разрешите доступ к микрофону и камере и повторите вызов."); return }
        conversation = id
        status = "Подключаемся…"
        busy = true
        CallPromptSession.dismissed.add(id)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        callScope = scope
        scope.launch {
            try {
                val owner = checkNotNull(session.currentUserId())
                launch {
                    session.sessionUserId.collect { if (it != owner) hangUp("Звонок завершён при смене аккаунта") }
                }
                val response = account.joinCall(id)
                ensureActive()
                check(response is Outcome.Success)
                val grant = response.value
                val options = connectOptions(grant)
                val current = LiveKit.create(applicationContext)
                room = current
                current.videoTrackCaptureDefaults = current.videoTrackCaptureDefaults.copy(captureParams = when (height) {
                    360 -> VideoPreset169.H360.capture
                    1080 -> VideoPreset169.H1080.capture
                    else -> VideoPreset169.H720.capture
                })
                launch(start = CoroutineStart.UNDISPATCHED) {
                    current.events.collect { event ->
                        when (event) {
                            is RoomEvent.Disconnected -> if (current === room) hangUp("Соединение завершено")
                            is RoomEvent.Reconnecting -> status = "Восстанавливаем соединение…"
                            is RoomEvent.Reconnected -> status = ""
                            else -> Unit
                        }
                    }
                }
                current.connect(grant.url, grant.token, options)
                ensureActive()
                check(current.localParticipant.setMicrophoneEnabled(true))
                status = ""
                if (video && !current.localParticipant.setCameraEnabled(true)) status = "Камера недоступна"
                busy = false
            } catch (cancel: CancellationException) {
                if (isActive) hangUp("Подключение прервано")
                throw cancel
            } catch (_: Exception) {
                if (isActive) hangUp("Не удалось подключиться. Проверьте доступ к сети и разрешения.")
            }
        }
    }

    private fun control(action: suspend (Room) -> Boolean) {
        val current = room ?: return
        if (busy) return
        busy = true
        status = ""
        callScope?.launch {
            try {
                check(action(current))
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (isActive) status = "Не удалось изменить настройку звонка" }
            finally { if (current === room) busy = false }
        }
    }

    fun microphone(enabled: Boolean) = control { it.localParticipant.setMicrophoneEnabled(enabled) }

    fun camera(enabled: Boolean) = control {
        if (enabled) foreground(true)
        val result = it.localParticipant.setCameraEnabled(enabled)
        if (!enabled && result) foreground(false)
        result
    }

    fun flipCamera() = control {
        val track = it.localParticipant.getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack
        track?.switchCamera()
        track != null
    }

    fun share(data: Intent?) = control {
        // LiveKit starts its own mediaProjection foreground service after OS consent.
        val capture = data?.let { intent -> ScreenCaptureParams(intent, NOTIFICATION + 1, notification(true)) }
        it.localParticipant.setScreenShareEnabled(capture != null, capture)
    }

    fun hangUp(reason: String = "Звонок завершён") {
        callScope?.cancel()
        callScope = null
        val old = room
        room = null
        conversation = null
        busy = false
        status = reason
        runCatching { old?.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) { hangUp() }
    override fun onDestroy() {
        if (callScope != null) hangUp()
        super.onDestroy()
    }

    companion object {
        const val JOIN = "com.mango.messenger.JOIN_CALL"
        private const val END = "com.mango.messenger.END_CALL"
        private const val STOP_SHARE = "com.mango.messenger.STOP_SHARE"
        private const val CHANNEL = "mango_calls"
        private const val NOTIFICATION = 73241
    }
}
