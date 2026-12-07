package com.mango.messenger

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

/** External browser authorization; no password, browser cookie or refresh token in a deep link. */
class MangoLoginActivity : Activity() {
    private var verifier = ""
    private var state = ""
    private var started = false
    private var created = 0L
    private fun random(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        verifier = savedInstanceState?.getString("verifier") ?: random()
        state = savedInstanceState?.getString("state") ?: random()
        started = savedInstanceState?.getBoolean("started") ?: false
        created = savedInstanceState?.getLong("created") ?: SystemClock.elapsedRealtime()
        // A callback without the originating activity cannot create a new login.
        if (intent.data != null && savedInstanceState == null) finish()
    }
    override fun onSaveInstanceState(out: Bundle) {
        out.putString("verifier", verifier); out.putString("state", state)
        out.putBoolean("started", started); out.putLong("created", created)
        super.onSaveInstanceState(out)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent) }
    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        if (!started) {
            started = true
            val base = Uri.parse(BuildConfig.SERVER_URL)
            if (base.scheme != "https" || base.host.isNullOrBlank() || base.userInfo != null) { fail("Для Mango ID нужен HTTPS-адрес сервера"); return }
            val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val url = Uri.parse(BuildConfig.SERVER_URL.trimEnd('/') + "/v1/auth/oidc/mango/start").buildUpon()
                .appendQueryParameter("mobile_challenge", challenge).appendQueryParameter("mobile_state", state).build()
            try { startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE)) }
            catch (_: Exception) { fail("Не удалось открыть браузер для Mango ID") }
            return
        }
        val uri = intent.data
        if (uri == null) { finish(); return } // User returned without completing browser sign-in.
        val code = uri.getQueryParameter("code").orEmpty()
        val receivedState = uri.getQueryParameter("state").orEmpty()
        if (uri.scheme != "com.mango.messenger" || uri.host != "login" || !uri.path.isNullOrEmpty() || uri.fragment != null ||
            uri.userInfo != null || uri.port != -1 || uri.getQueryParameters("state").size != 1 || uri.getQueryParameters("code").size != 1 ||
            !code.matches(Regex("[A-Za-z0-9_-]{43}")) || !MessageDigest.isEqual(receivedState.toByteArray(), state.toByteArray()) ||
            SystemClock.elapsedRealtime() - created !in 0..600_000) {
            fail("Запрос входа истёк или не совпадает. Повторите вход с Mango ID"); return
        }
        setResult(RESULT_OK, Intent().putExtra("code", code).putExtra("verifier", verifier))
        verifier = ""; state = ""; finish()
    }
    private fun fail(message: String) { setResult(RESULT_CANCELED, Intent().putExtra("error", message)); finish() }
}

/** Only passes a URI to the private, already-running authorization activity. */
class MangoLoginCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri != null) startActivity(Intent(this, MangoLoginActivity::class.java).setData(uri)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
