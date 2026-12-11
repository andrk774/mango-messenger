package com.mango.messenger.ui.conversation

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.mango.core.model.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun AttachmentViewer(
    attachment: Attachment, gallery: List<Attachment>, caption: String,
    load: suspend (Attachment) -> File?, select: (Attachment) -> Unit,
    openExternal: (Attachment) -> Unit, close: () -> Unit,
) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var file by remember(attachment.id) { mutableStateOf<File?>(null) }
    var busy by remember(attachment.id) { mutableStateOf(true) }
    var error by remember(attachment.id) { mutableStateOf<String?>(null) }
    var retry by remember(attachment.id) { mutableIntStateOf(0) }
    var text by remember(attachment.id) { mutableStateOf<TextAttachmentPreview?>(null) }
    var pdfPage by remember(attachment.id) { mutableIntStateOf(0) }
    var pdfCount by remember(attachment.id) { mutableIntStateOf(0) }
    var bitmap by remember(attachment.id,pdfPage) { mutableStateOf<Bitmap?>(null) }
    var saveSource by remember { mutableStateOf<File?>(null) }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(attachment.mimeType)) { uri ->
        val source=saveSource;saveSource=null
        if(uri!=null&&source!=null)scope.launch {
            try { withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } } ?: error("Файл недоступен") } }
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){error="Не удалось сохранить файл. Повторите попытку."}
        }
    }
    LaunchedEffect(attachment.id,retry) {
        busy=true;error=null;file=null;text=null
        try {
            val loaded=load(attachment) ?: error("Не удалось открыть файл")
            file=loaded
            if(supportsTextPreview(attachment.mimeType,attachment.fileName)) {
                try { text=withContext(Dispatchers.IO){readTextAttachment(loaded)} }
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(_:Exception){error="Не удалось прочитать текст этого файла. Сохраните оригинал и откройте его в текстовом редакторе."}
            }
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){error="Не удалось загрузить или расшифровать вложение."}
        finally{busy=false}
    }
    LaunchedEffect(file,pdfPage) {
        val source=file ?: return@LaunchedEffect
        if(attachment.mimeType!="application/pdf")return@LaunchedEffect
        try {
            val rendered=withContext(Dispatchers.IO) {
                PdfRenderer(ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                    val count=renderer.pageCount
                    renderer.openPage(pdfPage.coerceIn(0,count-1)).use { page ->
                        val scale=minOf(2f,1600f/maxOf(page.width,page.height))
                        val image=Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                        image.eraseColor(android.graphics.Color.WHITE)
                        page.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        image to count
                    }
                }
            }
            bitmap=rendered.first;pdfCount=rendered.second
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){error="Не удалось открыть PDF. Можно сохранить оригинал."}
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(attachment.fileName,Modifier.weight(1f),maxLines=2,style=MaterialTheme.typography.titleSmall)
                    TextButton(onClick=close){Text("Закрыть")}
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF17191C)),contentAlignment=Alignment.Center) {
                    when {
                        busy -> CircularProgressIndicator()
                        error!=null -> Column(Modifier.padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(error!!,color=Color.White);TextButton(onClick={retry++}){Text("Повторить")}
                        }
                        attachment.mimeType.startsWith("image/") -> AsyncImage(file,attachment.fileName,Modifier.fillMaxSize(),contentScale=ContentScale.Fit,
                            onError={error="Формат изображения недоступен. Можно сохранить оригинал."})
                        attachment.mimeType.startsWith("video/") && file!=null -> LocalVideoPreview(file!!,attachment.fileName) { error="Не удалось воспроизвести видео. Можно сохранить оригинал." }
                        attachment.mimeType.startsWith("audio/") && file!=null -> Surface(Modifier.padding(16.dp),shape=MaterialTheme.shapes.large) {
                            VoicePlayback(attachment.id.value,load={file},durationMs=attachment.durationMs)
                        }
                        bitmap!=null -> Image(bitmap!!.asImageBitmap(),"Страница ${pdfPage+1}",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        text!=null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            if(text!!.truncated)Text("Показано начало файла (до 1 МБ). Сохраните оригинал, чтобы прочитать полностью.",color=Color.LightGray,modifier=Modifier.padding(bottom=12.dp))
                            SelectionContainer { Text(text!!.text.ifEmpty { "Файл пуст" },color=Color.White) }
                        }
                        attachment.mimeType=="application/pdf" -> CircularProgressIndicator()
                        else -> Text("Предпросмотр этого формата недоступен",Modifier.padding(24.dp),color=Color.White)
                    }
                }
                val index=gallery.indexOfFirst {it.id==attachment.id}
                if(index>=0&&gallery.size>1)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={select(gallery[(index-1+gallery.size)%gallery.size])}){Text("Предыдущее")}
                    Text("${index+1} из ${gallery.size}")
                    TextButton(onClick={select(gallery[(index+1)%gallery.size])}){Text("Следующее")}
                }
                if(pdfCount>1)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={pdfPage--},enabled=pdfPage>0){Text("Назад")};Text("${pdfPage+1} / $pdfCount")
                    TextButton(onClick={pdfPage++},enabled=pdfPage+1<pdfCount){Text("Вперёд")}
                }
                if(caption.isNotBlank())Text(caption,Modifier.padding(horizontal=16.dp,vertical=8.dp),maxLines=3)
                Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Button(onClick={saveSource=file;save.launch(attachment.fileName)},enabled=file!=null,modifier=Modifier.weight(1f)){Text("Сохранить")}
                    OutlinedButton(onClick={openExternal(attachment)},enabled=file!=null){Text("Открыть в…")}
                }
            }
        }
    }
}

/** Plays only the already downloaded/decrypted local file; no external URL. */
@Composable
private fun LocalVideoPreview(file:File,name:String,onError:()->Unit) {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val reportError by rememberUpdatedState(onError)
    var view by remember(file) { mutableStateOf<android.widget.VideoView?>(null) }
    DisposableEffect(lifecycle,view) {
        val video=view
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_STOP)video?.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer);video?.stopPlayback() }
    }
    AndroidView(modifier=Modifier.fillMaxSize(),factory={ context ->
        android.widget.VideoView(context).apply {
            contentDescription=name
            setMediaController(android.widget.MediaController(context).also { it.setAnchorView(this) })
            setOnPreparedListener { seekTo(1) }
            setOnErrorListener { _,_,_->reportError();true }
            setVideoPath(file.absolutePath)
            view=this
        }
    })
}
