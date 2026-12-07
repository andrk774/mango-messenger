package com.mango.messenger.ui.settings

import android.annotation.SuppressLint
import android.os.Bundle
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.unit.dp
import android.webkit.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.mango.core.network.auth.SessionManager
import com.mango.core.network.di.AuthenticatedClient
import com.mango.core.network.di.PlainClient
import com.mango.messenger.BuildConfig
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** Non-exported gift window. Tokens never enter JavaScript or URLs. */
@AndroidEntryPoint
class GiftsActivity : ComponentActivity() {
    @Inject lateinit var session: SessionManager
    @Inject @PlainClient lateinit var plainClient: OkHttpClient
    @Inject @AuthenticatedClient lateinit var apiClient: OkHttpClient
    private val policy by lazy { GiftPagePolicy(BuildConfig.SERVER_URL) }
    private var web: WebView? = null
    private var port: WebMessagePort? = null
    private lateinit var container: LinearLayout
    private lateinit var status: TextView
    private val calls = java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Call>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        container.addView(androidx.compose.ui.platform.ComposeView(this).apply {
            setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { com.mango.core.designsystem.theme.MangoTheme {
                androidx.compose.material3.Surface {
                    androidx.compose.foundation.layout.Row(
                        modifier=androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),
                        verticalAlignment=androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.IconButton(onClick={finish()}) {
                            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack,"Назад")
                        }
                        androidx.compose.foundation.layout.Column {
                            androidx.compose.material3.Text("Подарки",style=androidx.compose.material3.MaterialTheme.typography.titleLarge)
                            androidx.compose.material3.Text("Каталог и ваша коллекция",style=androidx.compose.material3.MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } }
        })
        status = TextView(this).apply { text = "Подключаем подарки…"; setPadding(24,16,24,16) }
        container.addView(status)
        setContentView(container)
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            val user = session.currentUserId()
            if (user == null) { status.text = "Войдите в Mango Messenger, чтобы открыть подарки."; return@launch }
            if (!isFinishing && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && web == null) showGifts(user)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showGifts(expectedUser: String) {
        val view = WebView(this)
        web = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (request.method != "GET" || !policy.allowsAsset(request.url.toString())) return blocked(403)
                return try {
                    plainClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
                        .newCall(Request.Builder().url(request.url.toString()).build()).execute().use { response ->
                            check(response.isSuccessful)
                            val source = response.body.source()
                            check(!source.request(1_000_001))
                            val bytes = source.readByteArray()
                            WebResourceResponse(response.body.contentType()?.let { "${it.type}/${it.subtype}" } ?: "text/plain", "UTF-8", 200,"OK",
                                response.headers.toMultimap().mapValues { it.value.joinToString(",") }, ByteArrayInputStream(bytes))
                        }
                } catch (_: Exception) { blocked(503) }
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (web !== view || url != policy.entryUrl || port != null) return
                val channels = view.createWebMessageChannel()
                port = channels[0]
                channels[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(channel: WebMessagePort, message: WebMessage?) {
                        val raw = message?.data ?: return
                        if (raw.length > 16384) return
                        lifecycleScope.launch {
                            val reply = JSONObject()
                            try {
                                val request = JSONObject(raw)
                                reply.put("id",request.getLong("id"))
                                val path = request.getString("path")
                                val method = request.getString("method")
                                check(web === view && port === channel && view.url == policy.entryUrl)
                                check(session.currentUserId() == expectedUser && policy.allowsApi(path,method))
                                val body = if (method == "GET") null else request.get("body").toString().toRequestBody("application/json".toMediaType())
                                val result = withContext(Dispatchers.IO) {
                                    val call = apiClient.newBuilder().followRedirects(false).followSslRedirects(false)
                                        .readTimeout(180,TimeUnit.SECONDS).callTimeout(190,TimeUnit.SECONDS).build()
                                        .newCall(Request.Builder().url(BuildConfig.SERVER_URL.trimEnd('/')+"/v1"+path).method(method,body).build())
                                    calls.add(call)
                                    try { call.execute().use { response ->
                                        val source = response.body.source()
                                        check(!source.request(2_000_001)) { "Response too large" }
                                        val bytes = source.readByteArray()
                                        val data = if (path.startsWith("/gifts/art/") && response.isSuccessful)
                                            JSONObject().put("base64",android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP))
                                        else JSONTokener(String(bytes,Charsets.UTF_8)).nextValue()
                                        response.code to data
                                    }} finally { calls.remove(call) }
                                }
                                check(session.currentUserId() == expectedUser)
                                reply.put("status",result.first);reply.put("data",result.second)
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { reply.put("status",503);reply.put("data",JSONObject().put("message","Не удалось получить ответ. Проверьте соединение и повторите действие.")) }
                            if (web === view && port === channel) channel.postMessage(WebMessage(reply.toString()))
                        }
                    }
                })
                val origin = android.net.Uri.parse(BuildConfig.SERVER_URL).buildUpon().path("").query(null).fragment(null).build()
                view.postWebMessage(WebMessage("mango-native-gifts",arrayOf(channels[1])),origin)
                status.visibility = android.view.View.GONE
            }
        }
        container.addView(view,LinearLayout.LayoutParams(-1,0,1f))
        view.loadUrl(policy.entryUrl)
    }

    private fun blocked(code: Int) = WebResourceResponse("text/plain","UTF-8",code,"Unavailable",emptyMap(),
        ByteArrayInputStream("Подарки сейчас недоступны. Вернитесь и попробуйте снова.".toByteArray()))
    override fun onStop() {
        port?.close();port=null
        calls.forEach { it.cancel() };calls.clear()
        web?.let { it.stopLoading();container.removeView(it);it.destroy() };web=null
        status.visibility=android.view.View.VISIBLE
        super.onStop()
    }
}
