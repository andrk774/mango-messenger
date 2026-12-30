package com.mango.messenger.ui.conversation

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.PowerManager
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal val liveFileName = Regex("mango-live-[a-z0-9_-]{1,80}\\.gif")
internal fun livePrefs(context: Context) = context.getSharedPreferences("mango-live-playback", Context.MODE_PRIVATE)

internal fun InputStream.readLiveBytes(limit: Int = 10 * 1024 * 1024): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(result.size() + count <= limit)
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}

/** Bound the logical canvas, frame count and cumulative work before allocating a decoder. */
internal fun checkLiveGif(bytes: ByteArray): Int {
    require(bytes.size in 14..10 * 1024 * 1024)
    require(String(bytes, 0, 6, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a"))
    var i = 6
    fun byte(): Int { require(i < bytes.size); return bytes[i++].toInt() and 255 }
    fun word(): Int = byte() or (byte() shl 8)
    fun skip(count: Int) { i += count; require(i <= bytes.size) }
    fun table(flags: Int) { if (flags and 128 != 0) skip(6 shl (flags and 7)) }
    fun blocks() { while (true) { val n = byte(); if (n == 0) return; skip(n) } }
    val width = word()
    val height = word()
    require(width in 1..2048 && height in 1..2048)
    val flags = byte()
    skip(2)
    table(flags)
    var count = 0
    while (true) {
        when (byte()) {
            0x3b -> { require(count > 0 && i == bytes.size); return maxOf(width, height) }
            0x21 -> { skip(1); blocks() }
            0x2c -> {
                count++
                require(count <= 200 && count.toLong() * width * height <= 16_000_000L)
                val x = word()
                val y = word()
                require(word() in 1..(width - x) && word() in 1..(height - y))
                table(byte())
                require(byte() in 2..8)
                blocks()
            }
            else -> error("Invalid GIF block")
        }
    }
}

@Composable
internal fun LiveGif(
    key: Any, modifier: Modifier, load: suspend () -> ByteArray,
    fallback: @Composable () -> Unit,
) = androidx.compose.runtime.key(key) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var vector by remember { mutableStateOf<VectorArt?>(null) }
    var preferGif by remember { mutableStateOf(false) }
    val art = vector
    if (art != null && !preferGif) {
        LiveVector(art, modifier, replay = true, onFailure = { preferGif = true; loading = true })
    } else if (failed) fallback() else Box(modifier, contentAlignment = Alignment.Center) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { context ->
                LiveGifView(context).apply {
                    job = scope.launch {
                        try {
                            val bytes = withContext(Dispatchers.IO) { load() }
                            val match = if (preferGif) null else withContext(Dispatchers.Default) { VectorArt.identify(bytes) }
                            if (match == null) bind(decodeLiveGif(context, bytes)) else vector = match
                            loading = false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: LinkageError) {
                            failed = true
                        } catch (_: Exception) {
                            failed = true
                        }
                    }
                }
            },
            onRelease = { it.release() },
        )
        if (loading) CircularProgressIndicator(Modifier.size(24.dp))
    }
}

private class LiveGifView(context: Context) : ImageView(context), ViewTreeObserver.OnPreDrawListener {
    var job: Job? = null
    private var frame: LiveGifFrame? = null
    private val prefs = livePrefs(context)
    private val power = context.getSystemService(PowerManager::class.java)
    private val visible = Rect()
    private val playback = LivePlayback()
    private var mode = "loop"
    private var saving = false
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refresh()
    }

    init {
        contentDescription = "Повторить анимацию"
        scaleType = ScaleType.FIT_CENTER
        isFocusable = true
        setOnClickListener { sync(tap = true) }
    }

    fun bind(result: LiveGifFrame) {
        frame = result
        setImageDrawable(result.drawable)
        refresh()
    }

    fun release() {
        job?.cancel()
        setImageDrawable(null)
        frame?.release()
        frame = null
    }

    private fun refresh() {
        mode = prefs.getString("mode", "loop") ?: "loop"
        saving = power?.isPowerSaveMode == true
        sync()
    }

    private fun sync(tap: Boolean = false, detached: Boolean = false) {
        val current = frame ?: return
        val active = !detached && isAttachedToWindow && hasWindowFocus() && windowVisibility == VISIBLE &&
            isShown && getLocalVisibleRect(visible)
        when (playback.update(active, mode, saving || !ValueAnimator.areAnimatorsEnabled(), tap)) {
            LivePlayback.Action.ONCE -> current.play(loop = false)
            LivePlayback.Action.LOOP -> current.play(loop = true)
            LivePlayback.Action.STOP -> current.stop()
            LivePlayback.Action.KEEP -> Unit
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(listener)
        ContextCompat.registerReceiver(context, battery, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        viewTreeObserver.addOnPreDrawListener(this)
        refresh()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        context.unregisterReceiver(battery)
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        sync(detached = true)
        super.onDetachedFromWindow()
    }

    override fun onPreDraw(): Boolean {
        sync()
        return true
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        sync(detached = !isVisible)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        sync(detached = !hasWindowFocus)
    }
}
