package com.mango.messenger.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mango.core.data.repository.SyncSnapshot
import com.mango.core.datastore.*
import com.mango.core.designsystem.component.SectionHeader
import com.mango.messenger.ui.format.FileSizeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Only downloaded media. Recorder drafts, queued sources, databases and the E2EE vault are excluded. */
internal fun downloadedCacheFiles(cacheDir: File): List<File> {
    val root=File(cacheDir.canonicalFile,"attachments")
    if(root.canonicalFile!=root.absoluteFile)return emptyList()
    val downloadedId=Regex("(?:[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}|e2ee-[a-zA-Z0-9-]{1,280})")
    return root.listFiles().orEmpty().filter { it.isDirectory && downloadedId.matches(it.name) && it.canonicalFile==it.absoluteFile }
        .flatMap { folder -> folder.walkTopDown().onEnter { it.canonicalFile==it.absoluteFile }.filter { it.isFile && it.canonicalFile==it.absoluteFile }.toList() }
}

internal fun clearDownloadedCache(cacheDir: File): Int = downloadedCacheFiles(cacheDir).count { !it.delete() && it.exists() }

@Composable
internal fun DataStorageSettings(sync: SyncSnapshot, settings: UserSettings, vm: SettingsViewModel) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var bytes by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { bytes=withContext(Dispatchers.IO){downloadedCacheFiles(context.cacheDir).sumOf {it.length()}} }
    SectionHeader("Память устройства")
    SettingsGroup {
        ListItem(headlineContent={Text("Скачанные вложения")},supportingContent={Text("Копии фото, видео и файлов для просмотра")},
            trailingContent={Text(bytes?.let { FileSizeFormatter.format(it) } ?: "…",color=MaterialTheme.colorScheme.primary)})
        OutlinedButton(onClick={confirmation=true},enabled=!busy && (bytes ?: 0L)>0,
            modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)) {Text(if(busy) "Очищаем…" else "Очистить кэш вложений")}
        Text("История, ключи шифрования и файлы в очереди отправки сохранятся. Для повторной загрузки вложений может понадобиться интернет.",
            Modifier.padding(16.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        notice?.let {Text(it,Modifier.padding(16.dp),style=MaterialTheme.typography.bodySmall)}
    }
    SectionHeader("Автозагрузка в открытом чате")
    SettingsGroup {
        DownloadModeRow("Фото и стикеры",settings.photoDownload,vm::setPhotoDownload)
        DownloadModeRow("Видео",settings.videoDownload,vm::setVideoDownload)
        DownloadModeRow("Голосовые сообщения",settings.voiceDownload,vm::setVoiceDownload)
        SwitchRow("Загружать в роуминге",settings.mediaInRoaming,vm::setMediaInRoaming,"По выбранным выше правилам; возможен расход мобильного трафика")
    }
    Text("Режим «Только по Wi-Fi» приостанавливает автозагрузку в сетях с оплатой по трафику. Любое вложение можно загрузить вручную нажатием. Документы загружаются только вручную.",
        Modifier.padding(20.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    SectionHeader("Синхронизация")
    SettingsGroup { SyncStatusRow(sync) }
    Spacer(Modifier.height(16.dp))
    if(confirmation) AlertDialog(onDismissRequest={confirmation=false},title={Text("Очистить скачанные копии?")},
        text={Text("Будет освобождено ${bytes?.let {FileSizeFormatter.format(it)} ?: "место"}. Сообщения и исходящие файлы не удаляются.")},
        confirmButton={TextButton(onClick={
            confirmation=false;busy=true
            scope.launch {
                try {
                    val failures=withContext(Dispatchers.IO){clearDownloadedCache(context.cacheDir)}
                    bytes=withContext(Dispatchers.IO){downloadedCacheFiles(context.cacheDir).sumOf {it.length()}}
                    notice=if(failures==0)"Кэш вложений очищен" else "Часть файлов занята. Попробуйте ещё раз."
                } catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(_:Exception){notice="Не удалось очистить кэш. Попробуйте ещё раз."}
                finally{busy=false}
            }
        }){Text("Очистить")}},dismissButton={TextButton(onClick={confirmation=false}){Text("Отмена")}})
}

private fun MediaDownloadMode.label()=when(this){MediaDownloadMode.NEVER->"Никогда";MediaDownloadMode.WIFI->"Только по Wi-Fi";MediaDownloadMode.ALWAYS->"Всегда"}

@Composable
private fun DownloadModeRow(title:String,selected:MediaDownloadMode,onSelect:(MediaDownloadMode)->Unit) {
    var open by remember {mutableStateOf(false)}
    Surface(onClick={open=true}) {
        ListItem(headlineContent={Text(title)},supportingContent={Text(selected.label())},
            trailingContent={Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)})
    }
    if(open) AlertDialog(onDismissRequest={open=false},title={Text(title)},text={Column {
        MediaDownloadMode.entries.forEach {mode-> Row(Modifier.fillMaxWidth().selectable(selected==mode,role=Role.RadioButton,onClick={onSelect(mode);open=false}).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
            RadioButton(selected==mode,onClick=null);Text(mode.label(),Modifier.padding(start=12.dp))
        }}
    }},confirmButton={TextButton(onClick={open=false}){Text("Отмена")}})
}
