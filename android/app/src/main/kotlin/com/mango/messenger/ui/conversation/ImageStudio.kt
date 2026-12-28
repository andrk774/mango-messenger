package com.mango.messenger.ui.conversation

import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

@Composable
internal fun ImageStudio(generate:suspend (String,String)->String, save:suspend (String,String,String)->Unit,available:suspend()->Boolean,onClose:()->Unit,onAnimate:((File)->Unit)?=null) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var prompt by rememberSaveable {mutableStateOf("")}
    var title by rememberSaveable {mutableStateOf("Стикер с ИИ")}
    var saveId by remember {mutableStateOf(UUID.randomUUID().toString())}
    var busy by remember {mutableStateOf(false)}
    var image by remember {mutableStateOf<File?>(null)}
    var error by remember {mutableStateOf<String?>(null)}
    var ready by remember {mutableStateOf<Boolean?>(null)}
    var attempt by remember {mutableIntStateOf(0)}
    val dark = isSystemInDarkTheme()
    val accent = if (dark) Color(0xFF74B3FF) else Color(0xFF2688EB)
    val paper = if (dark) Color(0xFF243345) else Color(0xFFEDEEF0)
    val surface = if (dark) Color(0xFF17232F) else Color.White
    val ink = if (dark) Color(0xFFE7EFF7) else Color(0xFF172B43)
    val muted = if (dark) Color(0xFFADBDCE) else Color(0xFF75869C)
    val line = if (dark) Color(0xFF3B4E62) else Color(0xFFD9E0EA)
    val fieldColors = TextFieldDefaults.colors(
        focusedContainerColor=paper,unfocusedContainerColor=paper,disabledContainerColor=paper,
        focusedTextColor=ink,unfocusedTextColor=ink,cursorColor=accent,
        focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent,
        disabledIndicatorColor=Color.Transparent
    )
    LaunchedEffect(attempt) {
        ready=null;error=null
        try {ready=available();if(ready==false)error="Генерация пока недоступна. Попробуйте проверить подключение ещё раз."}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){ready=false;error=e.message?:"Не удалось проверить доступность ИИ"}
    }
    Dialog(onDismissRequest={if(!busy)onClose()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize(),color=surface,contentColor=ink) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text("Стикер с ИИ",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    IconButton(enabled=!busy,onClick=onClose){Icon(Icons.Default.Close,"Закрыть генератор",tint=accent)}
                }
                HorizontalDivider(color=line)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                if(ready==true) {
                Text("Опишите персонажа, эмоцию и стиль. Готовую картинку можно добавить в ваш набор.",color=muted,style=MaterialTheme.typography.bodyMedium)
                Text("Описание изображения",color=muted,style=MaterialTheme.typography.labelLarge)
                TextField(value=prompt,onValueChange={if(it.length<=1500)prompt=it},enabled=!busy,
                    placeholder={Text("Рыжий кот радуется, без текста")},minLines=4,shape=RoundedCornerShape(12.dp),colors=fieldColors,modifier=Modifier.fillMaxWidth().semantics{contentDescription="Описание изображения"})
                Text("Провайдер ИИ получит только описание, без переписки. До 5 запросов за 24 часа вместе с подарками; сбои также учитываются.",color=muted,style=MaterialTheme.typography.bodySmall)
                }
                error?.let {Surface(color=MaterialTheme.colorScheme.errorContainer,shape=RoundedCornerShape(12.dp)){Text(it,Modifier.padding(14.dp),color=MaterialTheme.colorScheme.onErrorContainer,style=MaterialTheme.typography.bodyMedium)}}
                if(ready==null){LinearProgressIndicator(Modifier.fillMaxWidth(),color=accent);Text("Проверяем подключение…",color=muted)}
                if(ready==false)OutlinedButton(onClick={attempt++},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(12.dp),colors=ButtonDefaults.outlinedButtonColors(contentColor=accent)){Text("Проверить ещё раз")}
                if(busy){LinearProgressIndicator(Modifier.fillMaxWidth(),color=accent);Text("Обрабатываем запрос. Это может занять несколько минут.",color=muted,style=MaterialTheme.typography.bodySmall)}
                image?.let {Surface(shape=RoundedCornerShape(18.dp),color=paper,border=BorderStroke(1.dp,line)){AsyncImage(model=it,contentDescription="Предпросмотр стикера",modifier=Modifier.fillMaxWidth().height(240.dp).padding(16.dp))}}
                if(ready==true) Button(enabled=!busy && prompt.trim().length>=3,onClick={
                    busy=true;error=null
                    scope.launch {
                        try {
                            val encoded=generate(UUID.randomUUID().toString(),prompt.trim())
                            saveId=UUID.randomUUID().toString()
                            image=withContext(Dispatchers.IO){
                                require(encoded.length<=12_000_000)
                                val bytes=Base64.decode(encoded,Base64.DEFAULT)
                                val dir=File(context.cacheDir,"attachments/stickers").apply{mkdirs()}
                                File(dir,"ai-${UUID.randomUUID()}.png").apply{writeBytes(bytes)}
                            }
                        } catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){error=e.message?:"Не удалось создать изображение"}
                        finally{busy=false}
                    }
                },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=RoundedCornerShape(12.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFF2688EB),contentColor=Color.White)){Text(if(image==null)"Сгенерировать стикер" else "Создать другой вариант")}
                image?.let {file ->
                    if(onAnimate!=null)FilledTonalButton(enabled=!busy,onClick={onAnimate(file)},modifier=Modifier.fillMaxWidth()){
                        Text("Оживить стикер")
                    }
                    Text("Название стикера",color=muted,style=MaterialTheme.typography.labelLarge)
                    TextField(value=title,onValueChange={if(it.length<=64)title=it},enabled=!busy,
                        singleLine=true,shape=RoundedCornerShape(12.dp),colors=fieldColors,modifier=Modifier.fillMaxWidth().semantics{contentDescription="Название стикера"})
                    Button(enabled=!busy&&title.trim().isNotEmpty(),onClick={busy=true;error=null;scope.launch {
                        try {
                            val encoded=withContext(Dispatchers.IO){Base64.encodeToString(file.readBytes(),Base64.NO_WRAP)}
                            save(saveId,title.trim(),encoded);onClose()
                        }
                        catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){error=e.message?:"Не удалось сохранить стикер"}
                        finally{busy=false}
                    }},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=RoundedCornerShape(12.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFF2688EB),contentColor=Color.White)){Text("Добавить в мои стикеры")}
                    Text("Стикер сохранится в набор. Отправить его можно после выбора в чате.",color=muted,style=MaterialTheme.typography.bodySmall)
                }
                }
            }
        }
    }
}
