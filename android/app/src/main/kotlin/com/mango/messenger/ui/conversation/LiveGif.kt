@file:Suppress("DEPRECATION")

package com.mango.messenger.ui.conversation

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Movie
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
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
internal fun checkLiveGif(bytes: ByteArray) {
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
            0x3b -> { require(count > 0 && i == bytes.size); return }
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
) {
    var decoded by remember(key) { mutableStateOf<Movie?>(null) }
    var failed by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        try {
            decoded = withContext(Dispatchers.IO) {
                val bytes = load()
                checkLiveGif(bytes)
                checkNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val movie = decoded
    when {
        failed -> fallback()
        movie == null -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
        else -> androidx.compose.runtime.key(movie) {
            AndroidView(factory = { ctx -> LiveGifView(ctx, movie) }, modifier = modifier)
        }
    }
}

/** Movie is available on the full supported SDK range (including API 26).
 * We drive only visible frames. The one-shot clock resets on an explicit tap. */
private class LiveGifView(context: Context, private val movie: Movie) : View(context) {
    private val prefs = livePrefs(context)
    private val power = context.getSystemService(PowerManager::class.java)
    private val visible = Rect()
    private var startedAt = 0L
    private var manual = false
    private var played = false
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        manual = false
        played = false
        startedAt = 0L
        invalidate()
    }
    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        contentDescription = "Повторить анимацию"
        isFocusable = true
        setOnClickListener {
            startedAt = SystemClock.uptimeMillis()
            manual = true
            played = false
            invalidate()
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(listener)
        invalidate()
    }
    override fun onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        super.onDetachedFromWindow()
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        val pref = prefs.getString("mode", "loop")
        val save = pref == "save" || power?.isPowerSaveMode == true ||
            (android.os.Build.VERSION.SDK_INT >= 26 && !android.animation.ValueAnimator.areAnimatorsEnabled())
        val duration = movie.duration().coerceAtLeast(1)
        val now = SystemClock.uptimeMillis()
        val active = isShown && windowVisibility == VISIBLE && hasWindowFocus() && getLocalVisibleRect(visible)
        if (active && startedAt == 0L) startedAt = now
        val elapsed = now - startedAt
        val repeat = !save && pref == "loop"
        if (startedAt != 0L && elapsed >= duration) {
            manual = false
            played = true
        }
        val play = active && (repeat || manual || (!save && !played)) && duration > 1
        movie.setTime(if (play) (elapsed % duration).toInt() else 0)
        val scale = minOf(width.toFloat() / movie.width(), height.toFloat() / movie.height())
        val restore = canvas.save()
        canvas.translate((width - scale * movie.width()) / 2, (height - scale * movie.height()) / 2)
        canvas.scale(scale, scale)
        movie.draw(canvas, 0f, 0f)
        canvas.restoreToCount(restore)
        if (play) postInvalidateDelayed(42)
    }
}
