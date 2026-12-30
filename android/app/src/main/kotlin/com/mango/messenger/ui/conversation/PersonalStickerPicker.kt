package com.mango.messenger.ui.conversation

import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import com.mango.core.network.PersonalStickerDto
import com.mango.core.network.PersonalStickerImageDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
internal fun PersonalStickerPicker(
    load:suspend()->List<PersonalStickerDto>, image:suspend(String,Boolean)->PersonalStickerImageDto,
    save:suspend(String,String,String)->Unit, delete:suspend(String)->Unit,
    onSend:suspend(Uri)->Boolean, onDismiss:()->Unit, onCreate:(()->Unit)?, onStudio:((Boolean)->Unit)?=null,
    onDraft:((Uri)->Unit)?=null,
) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var items by remember { mutableStateOf<List<PersonalStickerDto>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Uri?>(null) }
    var title by remember { mutableStateOf("") }
    var uploadId by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var preview by remember { mutableStateOf<Uri?>(null) }
    var removing by remember { mutableStateOf<PersonalStickerDto?>(null) }
    var standard by remember { mutableStateOf(false) }
    fun action(block:suspend()->Unit) { if(busy)return;busy=true;error=null;scope.launch {
        try{block()}catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Не удалось выполнить действие. Повторите попытку."}
        finally{busy=false}
    }}
    LaunchedEffect(reload){busy=true;try{items=load();error=null}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Не удалось загрузить стикеры"}finally{busy=false}}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){selected=uri;uploadId=UUID.randomUUID().toString();title="";error=null}
    }
    Dialog(onDismissRequest={if(!busy)onDismiss()},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.widthIn(max=580.dp).fillMaxWidth().padding(12.dp).safeDrawingPadding(),shape=RoundedCornerShape(28.dp)){
            Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){Text("Мои стикеры",style=MaterialTheme.typography.headlineSmall);Text("Ваш набор для любого настроения · ${items.size}",style=MaterialTheme.typography.bodySmall)}
                    IconButton(enabled=!busy,onClick=onDismiss){Icon(Icons.Default.Close,"Закрыть стикеры")}
                }
                if(onStudio!=null)LiveButtons(!busy,onStudio)
                if(onDraft!=null)VectorPicks(!busy,onDraft)
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let{Text(it,color=MaterialTheme.colorScheme.error);TextButton(enabled=!busy,onClick={reload++}){Text("Обновить набор")}}
                if(items.isEmpty()&&!busy)Text("Добавьте первую картинку — она появится здесь.",color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(items.isNotEmpty())LazyVerticalGrid(GridCells.Adaptive(104.dp),Modifier.heightIn(max=300.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    items(items,key={it.id}){item->
                        Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainer){
                            Box {
                                TextButton(enabled=!busy,onClick={action{
                                    val data=image(item.id,false)
                                    preview=withContext(Dispatchers.IO){
                                        require(data.image.length<=14*1024*1024)
                                        val extension=when(data.mimeType){"image/gif"->"gif";"image/jpeg"->"jpg";else->"png"}
                                        val dir=File(context.cacheDir,"attachments/stickers").apply{mkdirs()}
                                        val file=File(dir,"personal-${UUID.randomUUID()}.$extension").apply{writeBytes(Base64.decode(data.image,Base64.DEFAULT))}
                                        FileProvider.getUriForFile(context,"${context.packageName}.files",file)
                                    }
                                }}){Column(horizontalAlignment=Alignment.CenterHorizontally){
                                    StickerThumbnail(item.id,image)
                                    Text(item.title,maxLines=2,style=MaterialTheme.typography.labelMedium)
                                }}
                                IconButton(modifier=Modifier.align(Alignment.TopEnd).size(40.dp),enabled=!busy,onClick={removing=item}){Icon(Icons.Default.Delete,"Удалить ${item.title}",Modifier.size(18.dp))}
                            }
                        }
                    }
                }
                HorizontalDivider()
                Text("Добавить стикер",style=MaterialTheme.typography.titleMedium)
                OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=!busy,onClick={picker.launch(arrayOf("image/png","image/jpeg","image/gif"))}){Text(if(selected==null)"Выбрать картинку" else "Выбрать другую картинку")}
                Text("PNG, JPEG или GIF · до 10 МБ",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                selected?.let{uri->
                    StickerPreview(uri, Modifier.fillMaxWidth().height(140.dp))
                    OutlinedTextField(value=title,onValueChange={if(it.length<=64)title=it},enabled=!busy,label={Text("Название стикера")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    Button(modifier=Modifier.fillMaxWidth(),enabled=!busy&&title.trim().isNotEmpty(),onClick={action{
                        val encoded=withContext(Dispatchers.IO){
                            val bytes=context.contentResolver.openInputStream(uri)?.use{it.readBytesLimited(10*1024*1024)}?:error("Не удалось прочитать картинку")
                            Base64.encodeToString(bytes,Base64.NO_WRAP)
                        }
                        save(uploadId,title.trim(),encoded);selected=null;title="";items=load()
                    }}){Text("Добавить в мои стикеры")}
                }
                onCreate?.let{create->OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=!busy,onClick=create){Text("Создать стикер с ИИ")}}
                TextButton(enabled=!busy,onClick={standard=true}){Text("Стандартные стикеры Mango")}
                Text("В чат ничего не отправится до нажатия «Отправить».",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if(standard) StickerPicker(onSend={preview=it;standard=false;true},onOwnPicture={standard=false;picker.launch(arrayOf("image/png","image/jpeg","image/gif"))},onDismiss={standard=false})
    removing?.let{item->AlertDialog(onDismissRequest={if(!busy)removing=null},title={Text("Удалить стикер?")},text={Text("«${item.title}» исчезнет из набора. Отправленные сообщения сохранятся.")},confirmButton={TextButton(enabled=!busy,onClick={action{delete(item.id);removing=null;items=load()}}){Text("Удалить")}},dismissButton={TextButton(enabled=!busy,onClick={removing=null}){Text("Отмена")}})}
    preview?.let{uri->AlertDialog(onDismissRequest={if(!busy)preview=null},title={Text("Отправить стикер")},text={
        val size=Modifier.fillMaxWidth().height(240.dp)
        StickerPreview(uri, size)
    },confirmButton={Button(enabled=!busy,onClick={action{if(onSend(uri)){preview=null;onDismiss()}else error("Не удалось отправить стикер")}}){Text("Отправить")}},dismissButton={TextButton(enabled=!busy,onClick={preview=null}){Text("Отмена")}})}
}

@Composable
private fun StickerPreview(uri: Uri, size: Modifier) {
    val resolver = LocalContext.current.contentResolver
    var gif by remember(uri) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(uri) {
        gif = uri.lastPathSegment?.endsWith(".gif", true) == true || withContext(Dispatchers.IO) {
            try { resolver.getType(uri).equals("image/gif", true) } catch (_: RuntimeException) { false }
        }
    }
    when (gif) {
        true -> LiveGif(uri, size, load = { requireNotNull(resolver.openInputStream(uri)).use { it.readLiveBytes() } }) {
            Text("Предпросмотр GIF недоступен")
        }
        false -> AsyncImage(uri, "Предпросмотр стикера", size)
        null -> Box(size)
    }
}

@Composable private fun StickerThumbnail(id:String,load:suspend(String,Boolean)->PersonalStickerImageDto){
    var bytes by remember(id){mutableStateOf<ByteArray?>(null)}
    LaunchedEffect(id){try{val data=load(id,true);if(data.image.length<=500_000)bytes=Base64.decode(data.image,Base64.DEFAULT)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){bytes=null}}
    AsyncImage(bytes,"Стикер",Modifier.size(96.dp).padding(top=12.dp))
}

internal fun java.io.InputStream.readBytesLimited(limit:Int):ByteArray {
    val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
    while(true){val count=read(buffer);if(count<0)break;require(output.size()+count<=limit){"Картинка должна быть не больше 10 МБ"};output.write(buffer,0,count)}
    return output.toByteArray()
}
