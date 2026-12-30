package com.mango.messenger.ui.conversation

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

private const val ORIGIN = "https://live.mango.invalid"
private const val PAGE = "$ORIGIN/studio"
private val modes = setOf("loop", "once", "save")

/** A WebMessagePort is transferred only to the bundled application document.
 * No app credentials, JavascriptInterface, network requests or content URLs. */
private class LiveChannel {
    var port: WebMessagePort? = null
    var closed = false
    fun close() {
        closed = true
        port?.close()
        port = null
    }
}

private const val CONNECT = """
(function(){
  window.addEventListener("message",function(ev){
    if(ev.data!=="mango-live"||ev.ports.length!==1)return;
    const channel=ev.ports[0];
    window.MangoBridge=Object.freeze({
      send:(name,data)=>channel.postMessage("send:"+name+":"+data),
      setLoop:mode=>channel.postMessage("mode:"+mode)
    });
    let picker=null;
    document.addEventListener("click",event=>{
      const input=event.target;
      if(input instanceof HTMLInputElement && input.type==="file"){
        event.preventDefault();
        picker=input;
        channel.postMessage("pick");
      }
    },true);
    channel.onmessage=({data})=>{
      if(data.startsWith("open:")){
        const [,mode,gifts,dark,seed]=data.split(":");
        document.documentElement.style.colorScheme=dark==="1"?"dark":"light";
        document.documentElement.dataset.theme=dark==="1"?"dark":"light";
        window.beginLive(mode,gifts==="1",seed||undefined);
      } else if(data.startsWith("import:") && picker){
        const [,type,b64]=data.split(":");
        const source=atob(b64), bytes=new Uint8Array(source.length);
        for(let i=0;i<source.length;i++)bytes[i]=source.charCodeAt(i);
        const files=new DataTransfer();
        files.items.add(new File([bytes],"sticker."+type.split("/")[1],{type}));
        picker.files=files.files;
        picker.dispatchEvent(new Event("change",{bubbles:true}));
        picker=null;
      }
    };
    channel.postMessage("ready");
  },{once:true});
})();
"""

private fun importMessage(context: Context, uri: Uri): String {
    require(uri.scheme == "content" && uri.authority != context.packageName + ".files")
    val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readLiveBytes() }
    require(bytes.size > 1)
    val header = String(bytes, 0, minOf(bytes.size, 32), Charsets.ISO_8859_1)
    val type = when {
        header.startsWith("GIF87a") || header.startsWith("GIF89a") -> {
            checkLiveGif(bytes)
            "image/gif"
        }
        header.startsWith("RIFF") && header.substring(8).startsWith("WEBP") -> "image/webp"
        header.startsWith("\u0089PNG\r\n\u001a\n") -> "image/png"
        header.startsWith("\u00ff\u00d8\u00ff") -> "image/jpeg"
        bytes.size <= 1024 * 1024 && header.trimStart().startsWith("{") -> "application/json"
        else -> error("Unsupported sticker type")
    }
    return "import:$type:" + Base64.encodeToString(bytes, Base64.NO_WRAP)
}

private fun makeDraft(context: Context, message: String): Uri {
    val end = message.indexOf(':', 5)
    require(end in 6..110)
    val name = message.substring(5, end)
    return writeLiveDraft(context, name, Base64.decode(message.substring(end + 1), Base64.NO_WRAP))
}

internal fun writeLiveDraft(context: Context, name: String, bytes: ByteArray): Uri {
    require(liveFileName.matches(name))
    require(bytes.size <= 5 * 1024 * 1024)
    checkLiveGif(bytes)
    val folder = File(context.cacheDir, "attachments/stickers/live-${UUID.randomUUID()}")
    check(folder.mkdirs())
    val file = File(folder, name)
    return try {
        file.outputStream().use { it.write(bytes) }
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    } catch (e: Exception) {
        file.delete()
        folder.delete()
        throw e
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun LiveStudio(
    gifts: Boolean,
    source: (suspend () -> ByteArray)? = null,
    onAttach: (Uri) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val attach by rememberUpdatedState(onAttach)
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.45f
    val session = remember { LiveChannel() }
    var page by remember { mutableStateOf<String?>(null) }
    var seed by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !session.closed) scope.launch {
            busy = true
            try {
                val data = withContext(Dispatchers.IO) { importMessage(context, uri) }
                if (!session.closed) session.port?.postMessage(WebMessage(data))
                status = ""
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "Не удалось открыть файл. Выберите GIF, WebP, PNG, JPEG или JSON Lottie." }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        try {
            val content = withContext(Dispatchers.IO) {
                val html = context.assets.open("mango-live.html").bufferedReader().use { it.readText() }
                html to (source?.invoke()?.let { data ->
                    require(data.size in 1..10 * 1024 * 1024)
                    Base64.encodeToString(data, Base64.NO_WRAP)
                } ?: "")
            }
            seed = content.second
            page = content.first
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = "Не удалось загрузить редактор или изображение. Попробуйте ещё раз." }
    }
    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (gifts) "Живые подарки" else "Живые стикеры", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose, enabled = !busy) { Text("Закрыть") }
                }
                Text("Выбранная анимация добавится в черновик чата.", Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                if (busy || (page == null && status.isEmpty())) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (status.isNotEmpty()) Text(status, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.error)
                page?.let { html ->
                    val view = remember { WebView(context) }
                    DisposableEffect(view) {
                        view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = false
                            allowContentAccess = false
                            allowFileAccess = false
                            blockNetworkLoads = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            javaScriptCanOpenWindowsAutomatically = false
                            setSupportMultipleWindows(false)
                            cacheMode = WebSettings.LOAD_NO_CACHE
                        }
                        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
                        view.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                                WebResourceResponse("text/plain", "UTF-8", 403, "Offline", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                            override fun onPageFinished(view: WebView, url: String) {
                                if (session.closed || session.port != null || url != PAGE || view.url != PAGE) return
                                val ports = view.createWebMessageChannel()
                                session.port = ports[0]
                                ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                                    override fun onMessage(port: WebMessagePort, msg: WebMessage?) {
                                        val data = msg?.data ?: return
                                        if (session.closed || ports[0] !== session.port || view.url != PAGE || data.length > 7_000_000) return
                                        when {
                                            data == "ready" -> {
                                                val mode = livePrefs(context).getString("mode", "loop")?.takeIf { it in modes } ?: "loop"
                                                port.postMessage(WebMessage("open:$mode:${if(gifts) 1 else 0}:${if(dark) 1 else 0}:$seed"))
                                            }
                                            data.startsWith("mode:") -> data.removePrefix("mode:").takeIf { it in modes }?.let {
                                                livePrefs(context).edit().putString("mode", it).apply()
                                            }
                                            data == "pick" && !busy -> {
                                                try { picker.launch(arrayOf("image/gif","image/webp","image/png","image/jpeg","application/json","text/json","application/octet-stream")) }
                                                catch (_: Exception) { status = "Выбор файла недоступен." }
                                            }
                                            data.startsWith("send:") && !busy -> {
                                                busy = true
                                                scope.launch {
                                                    try {
                                                        val uri = withContext(Dispatchers.IO) { makeDraft(context, data) }
                                                        if (!session.closed) attach(uri)
                                                    } catch (e: CancellationException) { throw e }
                                                    catch (_: Exception) { status = "Не удалось добавить анимацию. Выберите другой файл." }
                                                    finally { busy = false }
                                                }
                                            }
                                        }
                                    }
                                })
                                view.evaluateJavascript(CONNECT) {
                                    if (!session.closed && view.url == PAGE)
                                        view.postWebMessage(WebMessage("mango-live", arrayOf(ports[1])), Uri.parse(ORIGIN))
                                }
                            }
                        }
                        view.loadDataWithBaseURL(PAGE, html, "text/html", "UTF-8", null)
                        onDispose {
                            session.close()
                            view.stopLoading()
                            view.destroy()
                        }
                    }
                    AndroidView(factory = { view }, modifier = Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun LiveButtons(enabled: Boolean, open: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Живые стикеры", "Подарки").forEachIndexed { index, label ->
            FilledTonalButton(
                modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                enabled = enabled,
                onClick = { open(index == 1) }
            ) { Text(label) }
        }
    }
}
