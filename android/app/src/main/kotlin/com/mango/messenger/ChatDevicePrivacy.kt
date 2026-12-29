package com.mango.messenger

import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import java.util.UUID
import java.util.WeakHashMap

/** Android-only hooks. Window and clipboard calls always run on the main thread. */
internal object ChatDevicePrivacy {
    private const val CLIP_MARKER = "com.mango.messenger.clip"
    private const val FLAG = WindowManager.LayoutParams.FLAG_SECURE
    private val protections = WeakHashMap<Window, Int>()
    private var pending: CopyLease? = null

    fun canAct(context: Context): Boolean {
        val lock = context.getSystemService(KeyguardManager::class.java) ?: return false
        return !lock.isKeyguardLocked && !lock.isDeviceLocked
    }

    fun hideRecents(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(false)
    }

    /** Navigation can briefly compose two protected conversations at once. */
    fun protect(context: Context): () -> Unit {
        val window = activity(context)?.window ?: return {}
        if (window !in protections && window.attributes.flags and FLAG != 0) return {}
        window.addFlags(FLAG)
        protections[window] = (protections[window] ?: 0) + 1
        return {
            val count = protections[window] ?: 0
            if (count > 1) protections[window] = count - 1
            else if (count == 1) {
                protections.remove(window)
                window.clearFlags(FLAG)
            }
        }
    }

    private tailrec fun activity(context: Context): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> activity(context.baseContext)
        else -> null
    }

    fun copy(context: Context, text: CharSequence) {
        val app = context.applicationContext
        val clipboard = app.getSystemService(ClipboardManager::class.java) ?: return
        val lease = CopyLease(UUID.randomUUID().toString(), SystemClock.elapsedRealtime() + 60_000)
        val clip = ClipData.newPlainText("Message", text)
        clip.description.extras = PersistableBundle().apply {
            putString(CLIP_MARKER, lease.id)
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        pending = lease
        // No copied text or activity reference in the callback. Focus may be required by Android.
        Handler(Looper.getMainLooper()).postDelayed({ expireCopy(app) }, 60_000)
    }

    fun expireCopy(context: Context) {
        val lease = pending ?: return
        val now = SystemClock.elapsedRealtime()
        if (now < lease.until) return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        try {
            val description = clipboard.primaryClipDescription ?: return
            if (lease.shouldClear(now, description.extras?.getString(CLIP_MARKER))) {
                if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
                else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            pending = null
        } catch (_: SecurityException) {
            // Retry on return to the foreground without inspecting clipboard text.
        }
    }
}

internal data class CopyLease(val id: String, val until: Long) {
    fun shouldClear(now: Long, marker: String?) = now >= until && marker == id
}

internal data class ChatNoticePolicy(val isProtected: Boolean, val mirror: Boolean, val preview: Boolean) {
    val localOnly get() = isProtected || !mirror
    val showText get() = !isProtected && preview
    val allowQuickActions get() = !isProtected
}
