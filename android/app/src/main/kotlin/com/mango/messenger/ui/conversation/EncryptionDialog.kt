package com.mango.messenger.ui.conversation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.mango.core.common.readUpTo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun EncryptionDialog(viewModel: ConversationViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var own by remember { mutableStateOf("") }
    var other by remember { mutableStateOf("") }
    var showOwnCard by remember { mutableStateOf(false) }
    var pasteCard by remember { mutableStateOf(false) }
    var fingerprint by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var archive by remember { mutableStateOf<com.mango.core.data.e2ee.HistoryArchive?>(null) }
    var recoveryCode by remember { mutableStateOf("") }
    var deviceId by remember { mutableStateOf("") }
    var deviceList by remember { mutableStateOf("") }
    var deviceChoices by remember { mutableStateOf<List<Pair<String,String>>>(emptyList()) }
    var revokeTarget by remember { mutableStateOf<String?>(null) }
    var controllerInfo by remember {mutableStateOf<com.mango.core.data.e2ee.SecureDevices?>(null)}
    var primaryController by remember {mutableStateOf("")}
    var backupControllers by remember {mutableStateOf<Set<String>>(emptySet())}
    var controllerConsent by remember {mutableStateOf(false)}
    var confirmControllers by remember {mutableStateOf(false)}
    var recovered by remember { mutableStateOf<List<com.mango.core.data.e2ee.RecoveredMessage>>(emptyList()) }
    var exportAttachment by remember {mutableStateOf<Pair<String,com.mango.core.data.e2ee.RecoveredFile>?>(null)}
    fun perform(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try { status = action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Не удалось настроить защиту" }
            finally { busy = false }
        }
    }
    val savePublicKey=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {uri->
        val card=own
        if(uri!=null && card.isNotEmpty())perform {
            withContext(Dispatchers.IO) {checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).use {it.write(card.toByteArray(Charsets.UTF_8))}}
            "Публичный файл сохранён. Закрытого ключа и переписки в нём нет."
        }
    }
    val loadPublicKey=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        if(uri!=null)perform {
            other="";fingerprint=""
            val card=withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openInputStream(uri)).use {
                    val bytes=it.readUpTo(4097)
                    require(bytes.size<=4096) {"Файл публичного ключа превышает 4 КБ"}
                    bytes.toString(Charsets.UTF_8)
                }
            }
            val value=JSONObject(card)
            require(value.optInt("version")==1 && value.optString("fingerprint").matches(Regex("[0-9a-f]{64}"))) {"Некорректный файл публичного ключа"}
            require(value.optJSONObject("identity")?.optString("device_id")?.matches(Regex("[a-zA-Z0-9-]{1,128}"))==true) {"Некорректное устройство"}
            other=card
            "Файл загружен. Сверьте отпечаток на экране другого устройства и введите его ниже. Ключ ещё не подтверждён."
        }
    }
    val saveArchive=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val prepared=archive
        if(uri!=null && prepared!=null)perform {
            withContext(Dispatchers.IO) {checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).use {it.write(prepared.archive.toByteArray())}}
            "Архив сохранён: ${prepared.count} сообщений и ${prepared.files} файлов. Сохраните код отдельно. Старая история входит только после её переноса в архив."
        }
    }
    val saveAttachment=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {uri->
        val selected=exportAttachment;exportAttachment=null
        if(uri!=null && selected!=null)perform {
            val bytes=viewModel.recoveredAttachment(selected.first,selected.second.id)
            try {withContext(Dispatchers.IO) {checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).use {it.write(bytes)}}}
            finally {bytes.fill(0)}
            "Файл из архива сохранён"
        }
    }
    val loadArchive=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null)perform {
            val text=withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openInputStream(uri)).use {
                    val bytes=it.readUpTo(com.mango.core.data.e2ee.RecoveryParts.MAX_ARCHIVE_BYTES+1)
                    require(bytes.size<=com.mango.core.data.e2ee.RecoveryParts.MAX_ARCHIVE_BYTES) {"Архив слишком большой"}
                    bytes.toString(Charsets.UTF_8)
                }
            }
            val count=viewModel.restoreEncryptedHistory(text,recoveryCode.trim());recoveryCode=""
            recovered=viewModel.recoveredHistory()
            "Восстановлено записей: $count. Текущие ключи отправки не заменены."
        }
    }
    revokeTarget?.let { target ->
        AlertDialog(onDismissRequest={revokeTarget=null},title={Text("Отозвать устройство во всех чатах?")},
            text={Text("Устройство потеряет доступ к защищённым чатам. До обновления ключей отправка в затронутых чатах будет приостановлена. Уже полученные копии удалить с него нельзя.")},
            confirmButton={TextButton(onClick={revokeTarget=null;perform {
                val result=viewModel.revokeEncryptionDevice(target)
                if(result.pendingGroups.isEmpty())"Устройство отозвано, ключи затронутых чатов обновлены"
                else "Устройство заблокировано. Обновления ключей ожидают чаты: ${result.pendingGroups.size}. Их создатели защиты должны завершить отзыв."
            }}){Text("Отозвать")}},dismissButton={TextButton(onClick={revokeTarget=null}){Text("Отмена")}})
    }
    if(confirmControllers)AlertDialog(onDismissRequest={confirmControllers=false},title={Text("Изменить управляющих защитой?")},
        text={Text("Основной: $primaryController\nРезервные: ${backupControllers.joinToString().ifEmpty { "не назначены" }}\nЭти участники смогут добавлять и исключать устройства, передавать управление. В групповом чате им также нужны права администратора.")},
        confirmButton={TextButton(enabled=!busy,onClick={confirmControllers=false;perform {
            viewModel.setEncryptionControllers(primaryController,backupControllers.toList())
            controllerInfo=viewModel.encryptionDevices();controllerConsent=false
            "Управляющие изменены. Решение подтверждено зашифрованной группой."
        }}){Text("Подтвердить")}},dismissButton={TextButton(onClick={confirmControllers=false}){Text("Отмена")}})
    Dialog(onDismissRequest = { if (!busy) onClose() }) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Защита переписки", style = MaterialTheme.typography.headlineSmall)
                Text("Ключи остаются на устройстве. Для чтения на другом устройстве потребуется подтверждение его ключа.")
                Button(enabled = !busy, onClick = { perform {
                    own = viewModel.localEncryptionCard(); "Публичный ключ готов. Он ещё не означает, что рабочие чаты зашифрованы."
                } }) { Text("Показать ключ устройства") }
                Button(enabled = !busy, onClick = { perform {
                    own = viewModel.prepareEncryption(); "Устройство зарегистрировано. Сверьте его ключ с собеседником."
                } }) { Text("Подготовить ключи") }
                if (own.isNotEmpty()) {
                    val ownFingerprint=remember(own) {JSONObject(own).getString("fingerprint")}
                    Text("Отпечаток этого устройства",style=MaterialTheme.typography.titleSmall)
                    androidx.compose.foundation.text.selection.SelectionContainer {Text(ownFingerprint.chunked(8).joinToString(" "),style=MaterialTheme.typography.bodySmall)}
                    Button(enabled=!busy,onClick={savePublicKey.launch("mango-device-key.json")}) {Text("Сохранить файл ключа")}
                    Text("Передайте публичный файл на другое устройство. Он не содержит закрытого ключа или переписки.",style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={showOwnCard=!showOwnCard}) {Text(if(showOwnCard)"Скрыть данные ключа" else "Показать данные публичного ключа")}
                    if(showOwnCard)OutlinedTextField(value = own, onValueChange = {}, readOnly = true, label = { Text("Публичная карточка устройства") }, maxLines = 5)
                    TextButton(onClick = {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Публичный ключ Mango", own))
                        status = "Публичная карточка скопирована"
                    }) { Text("Скопировать карточку") }
                }
                OutlinedButton(enabled=!busy,onClick={loadPublicKey.launch(arrayOf("application/json","application/octet-stream"))}) {Text("Открыть файл ключа другого устройства")}
                if(other.isNotBlank())Text("Публичная карточка загружена. Подтверждение ещё не выполнено.",style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=!busy,onClick={pasteCard=!pasteCard}) {Text(if(pasteCard)"Скрыть ручной ввод" else "Вставить публичную карточку вручную")}
                if(pasteCard)OutlinedTextField(value = other, onValueChange = { other = it.take(4096) }, label = { Text("Карточка другого устройства") }, enabled = !busy, maxLines = 5)
                OutlinedTextField(value = fingerprint, onValueChange = { fingerprint = it.filterNot(Char::isWhitespace).lowercase().take(64) }, label = { Text("Сверенный отпечаток — 64 символа") }, enabled = !busy)
                Text("Сверьте отпечаток лично или по независимому каналу. Данные сервера сами по себе не подтверждают ключ.", style = MaterialTheme.typography.bodySmall)
                Button(enabled = !busy && other.isNotBlank() && fingerprint.length == 64, onClick = { perform {
                    viewModel.confirmEncryptionDevice(other, fingerprint)
                    deviceId=JSONObject(other).getJSONObject("identity").getString("device_id")
                    other = ""; fingerprint = ""; "Ключ подтверждён на этом устройстве"
                } }) { Text("Подтвердить устройство") }
                Text("Переход пока предназначен для испытаний: защищены новые сообщения и вложения до 8 МБ. Старую историю можно перенести в архив для чтения; серверные исходники при этом сохраняются. Серверный ИИ не получает защищённую переписку.")
                Button(enabled = !busy, onClick = { perform {
                    viewModel.activateEncryption(); "Новые сообщения этого чата защищены"
                } }) { Text("Настроить защищённый чат") }
                Button(enabled=!busy,onClick={perform {
                    val result=viewModel.migrateLegacyHistory();recovered=viewModel.recoveredHistory()
                    "Перенесено сообщений: ${result.messages}, файлов: ${result.files}. Они доступны в чате. Серверные исходники сохранены."
                }}) {Text("Перенести старую историю чата")}
                HorizontalDivider()
                Text("Устройства этого чата",style=MaterialTheme.typography.titleMedium)
                TextButton(enabled=!busy,onClick={perform {
                    val info=viewModel.encryptionDevices()
                    deviceList="Устройства защищённого чата"
                    deviceChoices=info.members.map {it.deviceId to it.accountId}
                    "Управляет защитой: "+info.controller
                }}) {Text("Показать устройства")}
                if(deviceList.isNotEmpty())Text(deviceList,style=MaterialTheme.typography.bodySmall)
                for((id,label) in deviceChoices)OutlinedButton(enabled=!busy,onClick={deviceId=id},modifier=Modifier.fillMaxWidth()) {
                    Column {Text(label);Text(id,style=MaterialTheme.typography.bodySmall)}
                }
                OutlinedTextField(value=deviceId,onValueChange={deviceId=it.take(128)},label={Text("Идентификатор устройства")},enabled=!busy)
                Text("Добавление не открывает прежние сообщения. Удаление закрывает доступ к новым сообщениям после подтверждения; полученные копии остаются у устройства.",style=MaterialTheme.typography.bodySmall)
                Button(enabled=!busy&&deviceId.isNotBlank(),onClick={perform {viewModel.changeEncryptionDevice(deviceId.trim(),false);"Устройство добавлено"}}) {Text("Добавить подтверждённое устройство")}
                TextButton(enabled=!busy&&deviceId.isNotBlank(),onClick={perform {viewModel.changeEncryptionDevice(deviceId.trim(),true);"Устройство исключено из новых эпох этого чата"}}) {Text("Исключить устройство")}
                TextButton(enabled=!busy,onClick={perform {
                    deviceList="Устройства вашего аккаунта"
                    deviceChoices=viewModel.encryptionAccountDevices().map {
                        it.deviceId to if(it.revoked)"Отозвано · ждут обновления ключей: ${it.pendingGroups.size}" else "Активно"
                    }
                    "Устройства вашего аккаунта"
                }}) {Text("Все мои устройства")}
                TextButton(enabled=!busy&&deviceId.isNotBlank(),onClick={revokeTarget=deviceId.trim()}) {Text("Отозвать моё устройство во всех чатах")}
                TextButton(enabled=!busy,onClick={perform {viewModel.finishEncryptionRevocations();"Ключи этого чата обновлены после отзыва"}}) {Text("Завершить отзыв в этом чате")}
                HorizontalDivider()
                Text("Управление и восстановление",style=MaterialTheme.typography.titleMedium)
                Text("Назначьте резервного управляющего заранее. После потери основного устройства он сможет исключить его и добавить новое после независимой сверки ключа. Старую историю возвращает отдельный архив с кодом. Если потеряны все устройства управляющих, восстановить управление этой группой нельзя.",style=MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled=!busy,onClick={perform {
                    val info=viewModel.encryptionDevices();controllerInfo=info
                    primaryController=info.controller;backupControllers=info.recoveryControllers.toSet();controllerConsent=false
                    "Управляющие загружены из зашифрованной группы"
                }}){Text("Настроить управляющих")}
                controllerInfo?.let {info ->
                    Text("Основной: ${info.controller}\nРезервные: ${info.recoveryControllers.joinToString().ifEmpty { "не назначены" }}")
                    if(info.canManage) {
                        Text("Выберите основного управляющего:")
                        for(account in info.members.map {it.accountId}.distinct()) {
                            Row {RadioButton(selected=primaryController==account,enabled=!busy,onClick={primaryController=account;backupControllers=backupControllers-account;controllerConsent=false});Text(account)}
                        }
                        Text("Резервные управляющие (до 8):")
                        for(account in info.members.map {it.accountId}.distinct().filter {it!=primaryController}) {
                            Row {Checkbox(checked=account in backupControllers,enabled=!busy,onCheckedChange={checked->backupControllers=if(checked)backupControllers+account else backupControllers-account;controllerConsent=false});Text(account)}
                        }
                        Text("Все участники должны обновить Android и веб до совместимых версий. Старые версии не смогут принять новую политику.",style=MaterialTheme.typography.bodySmall)
                        Row {Checkbox(checked=controllerConsent,enabled=!busy,onCheckedChange={controllerConsent=it});Text("Подтверждаю обновление клиентов и передачу выбранным участникам права управлять защитой")}
                        Button(enabled=!busy&&controllerConsent&&primaryController.isNotBlank()&&backupControllers.size<=8,onClick={confirmControllers=true}) {Text("Сохранить управляющих")}
                    }else Text("Изменить права может действующий управляющий.")
                }
                HorizontalDivider()
                Text("Восстановление истории",style=MaterialTheme.typography.titleMedium)
                Text("Архив для чтения не подтверждает новое устройство. Старые ключи отправки из резервной копии не восстанавливаются.",style=MaterialTheme.typography.bodySmall)
                Text("Новый архив включает файлы. Общий предел содержимого — 16 МБ; при недоступном вложении или превышении лимита неполная копия не создаётся.",style=MaterialTheme.typography.bodySmall)
                Button(enabled=!busy,onClick={perform {
                    archive=viewModel.exportEncryptedHistory()
                    "Архив подготовлен и проверен. Сохраните файл и отдельный код."
                }}) {Text("Подготовить архив")}
                archive?.let { prepared ->
                    OutlinedTextField(value=prepared.key,onValueChange={},readOnly=true,label={Text("Код восстановления — храните отдельно")})
                    Button(enabled=!busy,onClick={saveArchive.launch("mango-encrypted-history.json")}) {Text("Сохранить архив")}
                }
                OutlinedTextField(value=recoveryCode,onValueChange={recoveryCode=it.take(64)},label={Text("Код для восстановления")},enabled=!busy,
                    visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())
                Button(enabled=!busy&&recoveryCode.isNotBlank(),onClick={loadArchive.launch(arrayOf("application/json","application/octet-stream"))}) {Text("Открыть архив")}
                TextButton(enabled=!busy,onClick={perform {recovered=viewModel.recoveredHistory();"В архиве ${recovered.size} сообщений"}}) {Text("Восстановленная история")}
                for(message in recovered.takeLast(100)) {
                    if(message.fromLegacy)Text("Импортировано из истории до E2EE",style=MaterialTheme.typography.labelSmall)
                    Text(message.date+" · "+message.sender,style=MaterialTheme.typography.labelSmall)
                    Text(message.body)
                    for(file in message.files) {
                        if(file.available)TextButton(enabled=!busy,onClick={exportAttachment=message.group to file;saveAttachment.launch(file.fileName)}) {Text("Сохранить ${file.fileName}")}
                        else Text("${file.fileName} — файл не включён в старый архив",style=MaterialTheme.typography.bodySmall)
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                TextButton(enabled = !busy, onClick = onClose) { Text("Закрыть") }
            }
        }
    }
}
