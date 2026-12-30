package com.mango.messenger.ui.conversation

import android.animation.ValueAnimator
import android.content.*
import android.net.Uri
import android.os.PowerManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.alexzhirkevich.compottie.LottieCompositionSpec
import io.github.alexzhirkevich.compottie.rememberLottieComposition
import io.github.alexzhirkevich.compottie.rememberLottiePainter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun liveVectorMode(): String {
    val context = LocalContext.current
    val prefs = remember(context) { livePrefs(context) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    fun read() = if (power?.isPowerSaveMode == true || !ValueAnimator.areAnimatorsEnabled()) "save"
        else prefs.getString("mode", "loop") ?: "loop"
    var mode by remember(context) { mutableStateOf(read()) }
    DisposableEffect(context) {
        val change = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> mode = read() }
        val saver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { mode = read() }
        }
        prefs.registerOnSharedPreferenceChangeListener(change)
        ContextCompat.registerReceiver(context, saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(change)
            context.unregisterReceiver(saver)
        }
    }
    return mode
}

@Composable
internal fun LiveVector(
    art: VectorArt,
    modifier: Modifier,
    replay: Boolean = false,
    reaction: Boolean = false,
    onFailure: (() -> Unit)? = null,
) = key(art) {
    val context = LocalContext.current
    val result = rememberLottieComposition(art) {
        val json = context.assets.open("motion/${art.id}.json").bufferedReader().use { it.readText() }
        LottieCompositionSpec.JsonString(json)
    }
    val composition = result.value
    if (composition == null) {
        if (result.isFailure) LaunchedEffect(art) { onFailure?.invoke() }
        Box(modifier, contentAlignment = Alignment.Center) { Text(art.emoji) }
    } else {
        val mode = liveVectorMode()
        val playback = remember { LivePlayback() }
        val focused = LocalWindowInfo.current.isWindowFocused
        var visible by remember { mutableStateOf(false) }
        var progress by remember { mutableFloatStateOf(0f) }
        var taps by remember { mutableIntStateOf(0) }
        var consumed by remember { mutableIntStateOf(0) }
        LaunchedEffect(visible, focused, mode, taps, reaction) {
            val action = playback.update(
                active = visible && focused,
                mode = if (reaction && mode == "loop") "once" else mode,
                limited = !ValueAnimator.areAnimatorsEnabled(),
                tap = taps != consumed,
            )
            consumed = taps
            if (action != LivePlayback.Action.LOOP && action != LivePlayback.Action.ONCE) return@LaunchedEffect
            val duration = composition.duration.inWholeNanoseconds.coerceAtLeast(1L)
            val start = withFrameNanos { it }
            while (ValueAnimator.areAnimatorsEnabled()) {
                val elapsed = withFrameNanos { it } - start
                if (action == LivePlayback.Action.ONCE && elapsed >= duration) {
                    progress = 1f
                    break
                }
                progress = (elapsed % duration).toFloat() / duration
            }
        }
        val painter = rememberLottiePainter(composition = composition, progress = { progress })
        Image(painter, if (reaction) art.emoji else art.label, modifier
            .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
            .then(if (replay) Modifier.clickable(onClickLabel = "Повторить анимацию") { taps++ } else Modifier))
    }
}

@Composable
internal fun VectorReaction(emoji: String, size: Dp, otherwise: @Composable () -> Unit) {
    val art = VectorArt.entries.find { it.emoji == emoji }
    if (art == null) otherwise() else LiveVector(art, Modifier.size(size), reaction = true)
}

@Composable
internal fun VectorPicks(enabled: Boolean, onDraft: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("В черновик", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VectorArt.entries.forEach { art ->
                FilledTonalButton(
                    onClick = {
                        if (!preparing) {
                            preparing = true
                            failed = false
                            scope.launch {
                                try {
                                    val uri = withContext(Dispatchers.IO) {
                                        val gif = context.assets.open("motion/${art.id}.gif").use { it.readLiveBytes() }
                                        check(VectorArt.identify(gif) == art)
                                        writeLiveDraft(context, "mango-live-winter-${art.id}.gif", gif)
                                    }
                                    onDraft(uri)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    failed = true
                                } finally {
                                    preparing = false
                                }
                            }
                        }
                    },
                    enabled = enabled && !preparing,
                    shape = MaterialTheme.shapes.large,
                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 2.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        LiveVector(art, Modifier.size(56.dp))
                        Text(art.label, style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (failed) Text("Не удалось добавить анимацию в черновик", color = MaterialTheme.colorScheme.error)
    }
}
