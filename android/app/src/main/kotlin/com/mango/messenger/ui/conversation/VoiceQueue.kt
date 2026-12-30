package com.mango.messenger.ui.conversation

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/** Only clips explicitly queued by the listener can start after this one. */
internal class VoiceQueue(private val context: Context, private val scope: CoroutineScope) {
    private var engine: ExoPlayer? = null
    private var request: Job? = null
    private val queued = mutableStateMapOf<String, suspend () -> File?>()
    val pending get() = queued.keys
    var active by mutableStateOf<String?>(null)
        private set
    var file by mutableStateOf<File?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var duration by mutableIntStateOf(0)
        private set
    var position by mutableIntStateOf(0)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var skipSilence by mutableStateOf(false)
        private set
    private var order = emptyList<String>()

    fun enqueue(key: String, load: suspend () -> File?) {
        if (queued.remove(key) == null) {
            queued[key] = load
            order = order + key
        } else order = order - key
    }

    fun retain(ids: Set<String>) {
        if (active?.let { it !in ids } == true) clear()
        for (key in order) if (key !in ids) {
            queued.remove(key)
            order = order - key
        }
    }

    fun toggle(key: String, load: suspend () -> File?) {
        val player = engine
        if (active == key && player != null && error == null && !loading) {
            if (player.playWhenReady) player.pause() else player.play()
            return
        }
        request?.cancel()
        queued.remove(key)
        order = order - key
        engine?.stop()
        active = key
        loading = true
        error = null
        position = 0
        duration = 0
        file = null
        request = scope.launch {
            try {
                val local = checkNotNull(load())
                ensureActive()
                file = local
                val current = engine ?: createPlayer().also { engine = it }
                current.setMediaItem(MediaItem.fromUri(Uri.fromFile(local)))
                current.prepare()
                current.play()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail()
            }
        }
    }

    private fun createPlayer(): ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .setUsage(C.USAGE_MEDIA).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build().apply {
            setPlaybackSpeed(speed)
            setSkipSilenceEnabled(skipSilence)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                override fun onPlayerError(error: PlaybackException) { fail() }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_READY -> {
                            loading = false
                            this@VoiceQueue.duration = (engine?.duration ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                        }
                        Player.STATE_ENDED -> {
                            val next = order.firstOrNull()
                            val loader = next?.let { queued[it] }
                            if (next != null && loader != null) toggle(next, loader) else clear()
                        }
                    }
                }
            })
        }

    private fun fail() {
        loading = false
        playing = false
        error = "Не удалось воспроизвести запись. Попробуйте снова."
    }

    fun cycleSpeed() {
        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        engine?.setPlaybackSpeed(speed)
    }

    fun toggleSilence() {
        skipSilence = !skipSilence
        engine?.setSkipSilenceEnabled(skipSilence)
    }

    fun seek(fraction: Float) {
        if (duration > 0 && fraction.isFinite()) {
            position = (fraction.coerceIn(0f, 1f) * duration).toInt()
            engine?.seekTo(position.toLong())
        }
    }

    fun tick() { position = engine?.currentPosition?.toInt()?.coerceAtLeast(0) ?: 0 }

    fun clear() {
        request?.cancel()
        engine?.release()
        engine = null
        queued.clear()
        order = emptyList()
        active = null
        file = null
        loading = false
        playing = false
        error = null
    }

    // One bounded, in-memory cache per conversation. Never write speech data to disk.
    private val previews = android.util.LruCache<String, List<Int>>(48)
    private val decoder = Mutex()
    suspend fun peaks(key: String, source: File): List<Int> = withContext(Dispatchers.Default) {
        decoder.withLock {
            previews.get(key)?.let { return@withLock it }
            val result = try {
                require(source.length() in 1..RussianSpeech.MAX_AUDIO.toLong())
                val bins = WaveformBins()
                decodeVoice(source.readBytes()) { samples, hz -> bins.add(samples, hz) }
                bins.values()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { emptyList() }
            previews.put(key, result)
            result
        }
    }
}

/** One peak per 20 ms, then reduce to at most 96 bars without losing short sounds. */
internal class WaveformBins {
    private val levels = mutableListOf<Float>()
    private var peak = 0f
    private var count = 0
    fun add(samples: FloatArray, rate: Int) {
        for (sample in samples) {
            peak = maxOf(peak, abs(sample))
            if (++count >= rate / 50) {
                levels.add(peak)
                count = 0
                peak = 0f
            }
        }
    }
    fun values(): List<Int> {
        val all = if (count > 0) levels + peak else levels
        val bars = minOf(96, all.size)
        return List(bars) { index ->
            val start = index * all.size / bars
            val end = (index + 1) * all.size / bars
            (sqrt(all.subList(start, end).max()) * 64).toInt()
        }
    }
}

@Composable
internal fun rememberVoiceQueue(): VoiceQueue {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val queue = remember(context, scope) { VoiceQueue(context, scope) }
    DisposableEffect(lifecycle, queue) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) queue.clear() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); queue.clear() }
    }
    LaunchedEffect(queue, queue.playing) {
        while (queue.playing) { queue.tick(); delay(200) }
    }
    return queue
}
