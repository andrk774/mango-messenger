package com.mango.messenger.ui.conversation

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mango.core.designsystem.theme.MangoTheme
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** No account and no send API: real gestures/encoders with a local receiving callback. */
private fun verifyMessengerChatNotes(i: Instrumentation): String {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val sent = AtomicInteger()
    val attempts = AtomicInteger()
    val copies = mutableListOf<File>()
    var reject = false
    lateinit var recorder: ChatNoteRecorder
    var video by mutableStateOf(false)
    var activity = i.startActivitySync(Intent(i.targetContext, ChatNoteTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ChatNoteTestActivity
    fun main(action: () -> Unit) = i.runOnMainSync(action)
    fun waitFor(label: String, test: () -> Boolean) {
        repeat(150) { var ok = false; main { ok = test() }; if (ok) return; Thread.sleep(100) }
        error(label)
    }
    fun nodes(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(n: AccessibilityNodeInfo?) { if (n == null) return; found.add(n); for (c in 0 until n.childCount) visit(n.getChild(c)) }
        visit(i.uiAutomation.rootInActiveWindow?.also { it.refresh() }); return found.filter { it.isVisibleToUser }
    }
    fun button(): Rect {
        val description = if (video) "Видеосообщение" else "Голосовое сообщение"
        repeat(100) {
            nodes().firstOrNull { it.contentDescription?.toString() == description }?.let { node -> return Rect().also(node::getBoundsInScreen) }
            Thread.sleep(100)
        }
        error("Missing recording button: " + nodes().map { "${it.text}|${it.contentDescription}" })
    }
    var downAt = 0L
    var x = 0f; var y = 0f
    fun event(action: Int, px: Float = x, py: Float = y) {
        val ev = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, px, py, 0)
        ev.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        check(i.uiAutomation.injectInputEvent(ev, true)); ev.recycle()
    }
    fun down() { val b = button(); x = b.exactCenterX(); y = b.exactCenterY(); downAt = SystemClock.uptimeMillis(); event(MotionEvent.ACTION_DOWN) }
    fun tap() { down(); Thread.sleep(70); event(MotionEvent.ACTION_UP); Thread.sleep(250) }
    fun hold() {
        down()
        waitFor("Hold did not start recording") { recorder.recording }
        // CameraX Start precedes the first encoded keyframe on a cold emulator.
        // Wait for actual recorded duration, not a fixed wall-clock delay.
        if (video) waitFor("Camera did not encode video") { recorder.seconds >= 2 }
        else Thread.sleep(2500)
    }
    fun click(text: String) {
        var found: AccessibilityNodeInfo? = null
        repeat(60) { if(found==null) { found=nodes().firstOrNull { it.text?.toString()==text }; if(found==null) Thread.sleep(100) } }
        var node = checkNotNull(found) { "Missing action: $text" }
        while (!node.isClickable && node.parent != null) node = node.parent
        check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    try {
        main {
            recorder = ChatNoteRecorder(i.targetContext, scope) { uri ->
                attempts.incrementAndGet()
                if (reject) throw java.io.IOException("Synthetic queue failure")
                val file = File.createTempFile("qa-note-", if (recorder.video) ".mp4" else ".m4a", i.targetContext.cacheDir)
                i.targetContext.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
                copies.add(file); sent.incrementAndGet()
            }
            activity.setContent { MangoTheme { Surface { Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                Text("Проверка записи · локальные данные")
                ChatNoteStatus(recorder)
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    ChatRecordButton(recorder, video, !recorder.sending && !recorder.retry, onMode = { video = !video }, onStart = { recorder.begin(video) })
                }
            } } } }
        }
        Thread.sleep(1000)
        tap(); waitFor("Tap did not select video") { video }; check(sent.get() == 0)
        tap(); waitFor("Tap did not select voice") { !video }; check(sent.get() == 0)
        hold(); event(MotionEvent.ACTION_UP)
        waitFor("Voice release did not send exactly once") { sent.get() == 1 && !recorder.sending }
        val voice = copies.last()
        MediaMetadataRetriever().use { retriever -> retriever.setDataSource(voice.path); check(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() >= 500) }
        hold()
        val moved = x - 120 * i.targetContext.resources.displayMetrics.density
        event(MotionEvent.ACTION_MOVE, moved); event(MotionEvent.ACTION_UP, moved)
        waitFor("Swipe did not cancel") { !recorder.active }
        check(sent.get() == 1)
        hold(); main { recorder.cancel() }; event(MotionEvent.ACTION_UP); Thread.sleep(250); check(sent.get() == 1)
        reject = true; hold(); event(MotionEvent.ACTION_UP)
        waitFor("Queue failure did not retain retry") { recorder.retry && !recorder.sending }
        check(sent.get() == 1); reject = false
        click("Повторить отправку"); waitFor("Retry failed") { sent.get() == 2 && !recorder.sending }
        check(attempts.get() == 3)
        tap(); check(video)
        hold(); event(MotionEvent.ACTION_UP)
        waitFor("Video release did not finalize and send") { sent.get() == 3 && !recorder.sending }
        MediaMetadataRetriever().use { retriever -> retriever.setDataSource(copies.last().path); check(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") }
        tap(); check(!video)
        hold(); main { activity.moveTaskToBack(true) }
        waitFor("Leaving the app did not cancel recording") { !recorder.active }
        check(sent.get() == 3) { "Background transition sent a recording: ${sent.get()}" }
        return "PASS: tap/hold/release voice and video; swipe and lifecycle cancel; queue failure and retry; no server sends."
    } finally {
        i.uiAutomation.takeScreenshot()?.let { bitmap -> File(i.targetContext.cacheDir, "chat-note-check.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
        main { runCatching { recorder.cancel() }; activity.finish(); scope.cancel() }
        copies.forEach { it.delete() }
    }
}

class ChatNoteGestureUiTest {
 @org.junit.Test fun voiceVideoGesturesAndRetry() {
  verifyMessengerChatNotes(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation())
 }
}
