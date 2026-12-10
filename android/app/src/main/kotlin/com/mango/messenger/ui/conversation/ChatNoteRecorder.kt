package com.mango.messenger.ui.conversation

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import androidx.camera.video.*
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File

/** A recording belongs to one chat. Cancellation and lifecycle loss never send it. */
internal class ChatNoteRecorder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val send: suspend (Uri) -> Unit,
) {
    var active by mutableStateOf(false); private set
    var video by mutableStateOf(false); private set
    var recording by mutableStateOf(false); private set
    var sending by mutableStateOf(false); private set
    var seconds by mutableIntStateOf(0); private set
    var levels by mutableStateOf(emptyList<Float>()); private set
    var error by mutableStateOf(""); private set
    var retry by mutableStateOf(false); private set
    private var audio: MediaRecorder? = null
    private var movie: Recording? = null
    private var file: File? = null
    private var ticker: Job? = null
    private var started = 0L
    private var held = false
    private var sendOnFinalize = false
    private var cancelled = false
    private var generation = 0

    fun notice(text: String) { error = text }
    fun begin(asVideo: Boolean) {
        if (active || sending || retry) return
        generation++; cancelled = false; held = true; sendOnFinalize = false; started = 0
        active = true; video = asVideo; recording = false; seconds = 0; levels = emptyList(); error = ""
        try {
            val dir = File(context.cacheDir, "attachments/notes").apply { mkdirs() }
            file = File.createTempFile("chat-note-", if (video) ".mp4" else ".m4a", dir)
            if (video) return // CameraX starts after its preview has bound to this lifecycle.
            val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
            audio = r
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(96000); r.setAudioSamplingRate(44100)
            r.setOutputFile(file!!.absolutePath)
            r.prepare(); r.start(); recording = true; started = SystemClock.elapsedRealtime()
            ticker = scope.launch {
                while (recording) {
                    seconds = ((SystemClock.elapsedRealtime() - started) / 1000).toInt()
                    val peak = runCatching { r.maxAmplitude / 32768f }.getOrDefault(0f)
                    levels = (levels + peak.coerceIn(0f, 1f)).takeLast(48)
                    if (seconds >= 290) { stopAudio(); error = "Лимит записи. Отпустите кнопку для отправки."; break }
                    delay(70)
                }
            }
        } catch (e: Exception) { cancel(); error = "Не удалось включить микрофон. Повторите запись." }
    }

    @android.annotation.SuppressLint("MissingPermission")
    fun startVideo(recorder: Recorder) {
        if (!active || !video || !held || movie != null || cancelled) return
        val target = file ?: return
        val ticket = generation
        try {
            movie = recorder.prepareRecording(context, FileOutputOptions.Builder(target)
                .setFileSizeLimit(49L * 1024 * 1024).setDurationLimitMillis(60000).build())
                .withAudioEnabled().start(ContextCompat.getMainExecutor(context)) { event ->
                    if (ticket != generation) { if (event is VideoRecordEvent.Finalize) target.delete(); return@start }
                    when (event) {
                        is VideoRecordEvent.Start -> { recording = true; started = SystemClock.elapsedRealtime() }
                        is VideoRecordEvent.Status -> { seconds = (event.recordingStats.recordedDurationNanos / 1_000_000_000).toInt() }
                        is VideoRecordEvent.Finalize -> {
                            movie = null; recording = false
                            val acceptable = !event.hasError() || event.error in setOf(
                                VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED, VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED)
                            if (cancelled || !acceptable || target.length() == 0L) {
                                target.delete(); file = null; active = false
                                if (!cancelled) error = "Не удалось сохранить видео. Повторите запись."
                            } else if (!held) finishReady(sendOnFinalize)
                            else error = "Лимит записи. Отпустите кнопку для отправки."
                        }
                    }
                }
        } catch (e: Exception) { cancel(); error = "Не удалось включить камеру с микрофоном." }
    }

    fun end(shouldSend: Boolean) {
        if (!active || sending) return
        held = false; sendOnFinalize = shouldSend
        if (!shouldSend) { cancel(); return }
        if (video) {
            val r = movie
            if (r != null) r.stop()
            else if (started > 0 && file?.length()?.let { it > 0 } == true) finishReady(true)
            else cancel() // Released before the camera became ready.
        } else { stopAudio(); finishReady(true) }
    }

    private fun stopAudio() {
        ticker?.cancel(); ticker = null
        val r = audio ?: return
        audio = null; recording = false
        try { r.stop() } catch (_: Exception) { file?.delete(); file = null }
        finally { r.release() }
    }

    private fun finishReady(shouldSend: Boolean) {
        active = false; recording = false
        val saved = file
        if (!shouldSend || cancelled || saved == null || saved.length() == 0L || SystemClock.elapsedRealtime() - started < 500) {
            saved?.delete(); file = null
            if (shouldSend && !cancelled) error = "Запись слишком короткая. Удерживайте кнопку дольше."
            return
        }
        sendSaved()
    }

    fun sendSaved() {
        val saved = file ?: return
        if (sending) return
        sending = true; retry = false; error = ""
        scope.launch {
            try {
                send(FileProvider.getUriForFile(context, context.packageName + ".files", saved))
                // The outbox now owns an encrypted copy, including while offline.
                saved.delete(); file = null
            } catch (e: CancellationException) { saved.delete(); file = null; throw e }
            catch (e: Exception) { retry = true; error = "Запись сохранена. Не удалось добавить в отправку: " + (e.message ?: "Повторите попытку") }
            finally { sending = false }
        }
    }

    fun cancel() {
        if (sending) return
        cancelled = true; held = false; sendOnFinalize = false; generation++
        ticker?.cancel(); ticker = null
        stopAudio(); runCatching { movie?.stop() }; runCatching { movie?.close() }; movie = null
        file?.delete(); file = null; active = false; recording = false; retry = false; started = 0
    }
}
