package com.mango.messenger.ui.conversation

import android.content.Context
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import coil3.ImageLoader
import coil3.asDrawable
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.gif.MovieDrawable
import coil3.gif.repeatCount
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.size.ScaleDrawable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pl.droidsonroids.gif.GifDrawable
import pl.droidsonroids.gif.GifDrawableBuilder
import java.util.concurrent.ScheduledThreadPoolExecutor

/** A tap always restarts playback. Regaining focus must not replay a completed one-shot. */
internal class LivePlayback {
    enum class Action { KEEP, STOP, ONCE, LOOP }
    private var previous = ""
    private var visible = false
    private var played = false

    fun update(active: Boolean, mode: String, limited: Boolean, tap: Boolean = false): Action {
        val policy = if (limited) "save" else mode
        val changed = previous != policy
        if (changed) played = false
        previous = policy
        val wasVisible = visible
        visible = active
        return when {
            !active -> if (wasVisible) Action.STOP else Action.KEEP
            !tap && wasVisible && !changed -> Action.KEEP
            policy == "loop" -> Action.LOOP
            tap || (policy == "once" && !played) -> {
                played = true
                Action.ONCE
            }
            else -> Action.STOP
        }
    }
}

/** Only already-authorized, bounded bytes are accepted. No URL fetcher or shared drawable cache. */
private object StickerDecoders {
    private var loader: ImageLoader? = null

    @Synchronized
    fun coil(context: Context): ImageLoader = loader ?: ImageLoader.Builder(context.applicationContext)
        .diskCache(null)
        .memoryCache(null)
        .build().also { loader = it }

    // GifDrawable.reset queues an asynchronous start. Serialize a subsequent stop behind it.
    val renderer by lazy {
        ScheduledThreadPoolExecutor(1) { task -> Thread(task, "StickerFrames").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
    }
}

internal class LiveGifFrame(val drawable: Drawable) {
    private val child = (drawable as? ScaleDrawable)?.child ?: drawable
    val native get() = child is GifDrawable
    private var released = false

    fun play(loop: Boolean) {
        if (released) return
        val animation = child as? Animatable ?: return
        animation.stop()
        if (child is GifDrawable) {
            child.loopCount = if (loop) 0 else 1
            child.reset()
        } else {
            val repeats = if (loop) -1 else 0
            if (Build.VERSION.SDK_INT >= 28 && child is AnimatedImageDrawable) child.repeatCount = repeats
            if (child is MovieDrawable) child.setRepeatCount(repeats)
            animation.start()
        }
    }

    fun stop() {
        if (released) return
        (child as? Animatable)?.stop()
        if (child is GifDrawable) {
            StickerDecoders.renderer.execute { if (!child.isRecycled) child.stop() }
        }
    }

    fun release() {
        if (released) return
        released = true
        drawable.callback = null
        (child as? Animatable)?.stop()
        if (child is GifDrawable) child.recycle()
    }
}

private suspend fun coilFrame(context: Context, bytes: ByteArray): LiveGifFrame {
    val factory = if (Build.VERSION.SDK_INT >= 28) AnimatedImageDecoder.Factory() else GifDecoder.Factory()
    val request = ImageRequest.Builder(context.applicationContext)
        .data(bytes)
        .decoderFactory(factory)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .allowHardware(false)
        .size(512, 512)
        .scale(Scale.FIT)
        .repeatCount(0)
        .build()
    val result = StickerDecoders.coil(context).execute(request)
    check(result is SuccessResult) { "GIF decode failed" }
    return LiveGifFrame(result.image.asDrawable(context.resources))
}

internal suspend fun decodeLiveGif(
    context: Context, bytes: ByteArray, preferNative: Boolean = Build.VERSION.SDK_INT < 28,
): LiveGifFrame {
    val size = withContext(Dispatchers.Default) { checkLiveGif(bytes) }
    if (!preferNative) {
        try {
            return coilFrame(context, bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A vendor ImageDecoder can reject a valid GIF. Fall through to the bundled decoder.
        }
    }
    var pending: GifDrawable? = null
    try {
        val drawable = withContext(Dispatchers.IO) {
            GifDrawableBuilder().from(bytes)
                .sampleSize((size / 512).coerceAtLeast(1))
                .taskExecutor(StickerDecoders.renderer)
                .build().also { pending = it; it.stop() }
        }
        return LiveGifFrame(drawable).also { pending = null }
    } catch (e: LinkageError) {
        // On devices without a matching ABI use Coil's software decoder on Android 8.
        if (!preferNative) throw e
        return coilFrame(context, bytes)
    } finally {
        // Includes cancellation while the result is being handed back to the main thread.
        pending?.recycle()
    }
}
