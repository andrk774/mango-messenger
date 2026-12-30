package com.mango.messenger.ui.conversation

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.mango.core.designsystem.component.ConversationTopAppBar
import com.mango.core.designsystem.component.EmptyState
import com.mango.core.designsystem.component.MessageBubble
import com.mango.core.designsystem.component.ReactionChipData
import com.mango.core.model.Attachment
import com.mango.core.model.Message
import com.mango.core.model.MessageType
import com.mango.core.model.SyncStatus
import com.mango.core.model.UserId
import com.mango.core.datastore.permits
import com.mango.messenger.ui.chats.initials
import com.mango.messenger.ui.format.FileSizeFormatter
import com.mango.messenger.ui.format.SystemEventFormatter
import com.mango.messenger.ui.format.TimeFormatters
import java.io.File

/**
 * Экран переписки.
 *
 * Список рисуется перевёрнутым (`reverseLayout`): новые сообщения внизу,
 * и при добавлении сообщения не нужно вручную прокручивать — позиция
 * сохраняется сама. Это же избавляет от скачка при догрузке истории вверх.
 */
@Composable
fun ConversationScreen(
    onNavigateBack: () -> Unit,
    onOpenInfo: (String) -> Unit,
    onOpenTask: (String) -> Unit,
    modifier: Modifier = Modifier,
    startWithStickers: Boolean = false,
    viewModel: ConversationViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val mediaNetwork = rememberMediaNetwork()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val protect = state.conversation?.e2eeRequired != false
    androidx.compose.runtime.DisposableEffect(context, protect) {
        val release = if (protect) com.mango.messenger.ChatDevicePrivacy.protect(context) else null
        onDispose { release?.invoke() }
    }
    var viewedAttachmentId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    state.messages.flatMap { it.attachments }.firstOrNull { it.id.value == viewedAttachmentId }?.let { attachment ->
        val owner=state.messages.firstOrNull { m -> m.attachments.any {it.id==attachment.id} }
        AttachmentViewer(attachment,state.messages.filterNot {it.isDeleted}.reversed().flatMap {it.attachments}.filter {it.mimeType.startsWith("image/")},owner?.text.orEmpty(),
            load=viewModel::imageFile,select={viewedAttachmentId=it.id.value},openExternal=viewModel::openAttachment,close={viewedAttachmentId=null})
    }
    var showEncryption by remember { mutableStateOf(false) }
    if (showEncryption) EncryptionDialog(viewModel, onClose = { showEncryption = false })
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { viewModel.refreshEncryptedChat(); kotlinx.coroutines.delay(5000) }
        }
    }
    var showCloudBox by remember(viewModel, state.currentUserId) { mutableStateOf(false) }
    if (showCloudBox) CloudBoxShareDialog(
        draft = state.composerText,
        busy = state.composerBusy,
        onAdd = { viewModel.onComposerChange(it); showCloudBox = false },
        onDismiss = { showCloudBox = false },
    )
    var showSearch by remember { mutableStateOf(false) }
    var showEmoji by remember { mutableStateOf(false) }
    var textAiReady by remember { mutableStateOf(false) }
    var textAiSelection by remember { mutableStateOf<Pair<String,String>?>(null) }
    var showTools by remember { mutableStateOf(false) }
    var aiDraft by remember { mutableStateOf("") }
    var taskDraft by remember { mutableStateOf<String?>(null) }
    var taskSource by remember { mutableStateOf<Message?>(null) }
    LaunchedEffect(viewModel, showTools){textAiReady=viewModel.textAiAvailable()}
    val replyTarget = state.messages.firstOrNull { it.senderId != state.currentUserId && !it.isDeleted && !it.text.isNullOrBlank() && it.syncStatus == SyncStatus.SYNCED }
    if(showTools) ChatToolsSheet(textAiReady, state.composerText.isNotBlank() && state.composerText.length <= MAX_IMPROVE_TEXT, replyTarget != null,
        onImprove={aiDraft=state.composerText;showTools=false;textAiSelection="" to "improve"},
        onReply={showTools=false;replyTarget?.let {textAiSelection=it.id.value to "reply"}},
        onAssistant={showTools=false;textAiSelection="" to "chat"},
        onTask={showTools=false;taskSource=null;taskDraft=state.composerText},onDismiss={showTools=false})
    textAiSelection?.let{ (id,action)->TextAiDialog(viewModel::textAi,action,id.takeIf {it.isNotEmpty()},initialText=aiDraft,
        onApply={ result ->
            viewModel.onComposerChange(if(action=="improve") result else state.composerText+if(state.composerText.isEmpty())result else "\n"+result)
            textAiSelection=null
        },onClose={textAiSelection=null}) }
    taskDraft?.let { initial -> ChatTaskDialog(initial,state.title,
        create={title,description,shared->viewModel.createChatTask(title,description,shared,taskSource)},
        onCreated={id->taskDraft=null;taskSource=null;onOpenTask(id)},onDismiss={taskDraft=null;taskSource=null}) }
    var showStickers by remember { mutableStateOf(startWithStickers) }
    var showStudio by remember { mutableStateOf(false) }
    var liveGifts by remember(viewModel) { mutableStateOf<Boolean?>(null) }
    var liveSource by remember(viewModel) { mutableStateOf<File?>(null) }
    var imageAiReady by remember { mutableStateOf(false) }
    LaunchedEffect(showStickers) {
        imageAiReady=false
        if(showStickers) try { imageAiReady=viewModel.imageAiAvailable() }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){imageAiReady=false}
    }
    if(showStudio) ImageStudio(viewModel::generateImage,viewModel::saveSticker,
        available=viewModel::imageAiAvailable,onClose={showStudio=false;showStickers=true},
        onAnimate={file->liveSource=file;liveGifts=false})
    if (showEmoji) EmojiPicker("Эмоджи", composerEmojis, onPick = {
        viewModel.onComposerChange(state.composerText + it)
    }, onDismiss = { showEmoji = false }, onStickers = { showEmoji = false; showStickers = true })
    if (showSearch) MessageSearchDialog(viewModel, onDismiss = { showSearch = false })

    // Системный выбор файла: приложению не нужно разрешение на чтение
    // всего хранилища — доступ даётся только к выбранному файлу.
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.addDraftFiles(uris)
    }
    val remainingAttachments = (20 - state.draftFiles.size).coerceAtLeast(1)
    val pickMedia = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(remainingAttachments.coerceAtLeast(2)),
    ) { uris -> viewModel.addDraftFiles(uris) }
    val pickSingleMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.addDraftFiles(listOf(uri))
    }
    if (showStickers) PersonalStickerPicker(load=viewModel::personalStickers,image=viewModel::stickerImage,
        save=viewModel::saveSticker,delete=viewModel::deleteSticker,onSend=viewModel::sendUncaptionedAttachment,
        onDismiss={showStickers=false},onCreate=if(imageAiReady){{showStickers=false;showStudio=true}}else null,
        onStudio={gifts->liveSource=null;liveGifts=gifts},
        onDraft={uri -> viewModel.addDraftFiles(listOf(uri)); showStickers=false})
    liveGifts?.let { gifts ->
        val file = liveSource
        LiveStudio(gifts,source=if(file==null)null else ({file.inputStream().use { it.readLiveBytes() }}),
            onAttach={uri->
                viewModel.addDraftFiles(listOf(uri))
                liveSource=null;liveGifts=null;showStudio=false;showStickers=false
            },onClose={liveSource=null;liveGifts=null})
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ConversationEvent.Message -> snackbarHostState.showSnackbar(event.text)
                is ConversationEvent.OpenFile -> {
                    val opened = openFile(context, event.file, event.mimeType)
                    if (!opened) snackbarHostState.showSnackbar("Нет приложения, чтобы открыть этот файл")
                }
            }
        }
    }

    // Check the actual item key. A fixed-size history window may receive new messages
    // without changing size, and index 0 alone is also reported before the first layout.
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    val visibleKeys by remember(listState) {
        derivedStateOf {
            val layout = listState.layoutInfo
            layout.visibleItemsInfo.filter {
                it.offset < layout.viewportEndOffset && it.offset + it.size > layout.viewportStartOffset
            }.mapNotNull { it.key as? String }
        }
    }
    val canRead = window.isWindowFocused && !showSearch && !showStickers && !showStudio &&
        !showEmoji && !showTools && !showCloudBox && !showEncryption && textAiSelection == null &&
        taskDraft == null && liveGifts == null && viewedAttachmentId == null
    val receipt = state.visibleReadSequence(visibleKeys, canRead)
    LaunchedEffect(lifecycleOwner, viewModel, receipt) {
        if (receipt == null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            kotlinx.coroutines.delay(300)
            if (window.isWindowFocused) viewModel.markRead(receipt)
        }
    }

    // Догрузка истории при приближении к началу переписки.
    val shouldLoadOlder by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && last >= total - 5
        }
    }
    LaunchedEffect(shouldLoadOlder, state.messages.lastOrNull()?.id) {
        if (shouldLoadOlder) {
            snapshotFlow { state.isLoadingHistory }.first { !it }
            viewModel.loadOlder()
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = com.mango.messenger.ui.settings.chatBackgroundColor(appearance.chatBackground),
        topBar = {
            ConversationTopAppBar(
                containerColor = com.mango.messenger.ui.settings.chatBackgroundColor(appearance.chatBackground),
                title = state.title,
                initials = state.title.initials(),
                avatarUrl = state.conversation?.avatarUrl,
                statusLine = when {
                    state.conversation?.e2eeRequired == true -> "Новые сообщения защищены · E2EE"
                    state.hasUnsent -> "${state.pendingOperations} в очереди отправки"
                    state.isGroup -> TimeFormatters.plural((state.conversation?.memberCount ?: 0).toLong(), "участник", "участника", "участников")
                    else -> null
                },
                onNavigateBack = onNavigateBack,
                onTitleClick = if (state.isGroup) ({ onOpenInfo(state.conversationId) }) else null,
                actions = {
                    var calls by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick={calls=true}) {Icon(Icons.Outlined.Call,contentDescription="Звонок")}
                        androidx.compose.material3.DropdownMenu(expanded=calls,onDismissRequest={calls=false},shape=RoundedCornerShape(20.dp)) {
                            androidx.compose.material3.DropdownMenuItem(text={Text("Аудиозвонок")},leadingIcon={Icon(Icons.Outlined.Call,null)},onClick={calls=false;context.startActivity(Intent(context,CallActivity::class.java).putExtra("conversationId",state.conversationId).putExtra("video",false))})
                            androidx.compose.material3.DropdownMenuItem(text={Text("Видеозвонок")},leadingIcon={Icon(Icons.Outlined.Videocam,null)},onClick={calls=false;context.startActivity(Intent(context,CallActivity::class.java).putExtra("conversationId",state.conversationId).putExtra("video",true))})
                        }
                    }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick={menu=true}) {Icon(Icons.Outlined.MoreVert,"Меню чата")}
                        androidx.compose.material3.DropdownMenu(expanded=menu,onDismissRequest={menu=false},shape=RoundedCornerShape(24.dp)) {
                            androidx.compose.material3.DropdownMenuItem(text={Text("Защита переписки")},onClick={menu=false;showEncryption=true})
                            androidx.compose.material3.DropdownMenuItem(text={Text("Поиск")},leadingIcon={Icon(Icons.Outlined.Search,null)},onClick={menu=false;showSearch=true})
                            if(state.isGroup) androidx.compose.material3.DropdownMenuItem(text={Text("Участники")},leadingIcon={Icon(Icons.Outlined.Info,null)},onClick={menu=false;onOpenInfo(state.conversationId)})
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding()) {
        ConversationBackdrop(com.mango.messenger.ui.settings.chatBackgroundColor(appearance.chatBackground),Modifier.matchParentSize())
        Column(Modifier.fillMaxSize()) {
            if (state.isEmpty) {
                EmptyState(
                    icon = Icons.AutoMirrored.Outlined.Chat,
                    title = "Сообщений пока нет",
                    description = "Напишите первое — оно отправится даже без сети.",
                    modifier = Modifier.weight(1f),
                )
            } else {
                MessageList(
                    messages = state.messages,
                    currentUserId = state.currentUserId,
                    senderNames = if (state.isGroup) state.memberNames else emptyMap(),
                    listState = listState,
                    onRetry = viewModel::retry,
                    onReaction = viewModel::react,
                    onOpenAttachment = { viewedAttachmentId=it.id.value },
                    loadImage = viewModel::imageFile,
                    autoPhotos = appearance.photoDownload.permits(mediaNetwork,appearance.mediaInRoaming),
                    autoVideos = appearance.videoDownload.permits(mediaNetwork,appearance.mediaInRoaming),
                    autoVoice = appearance.voiceDownload.permits(mediaNetwork,appearance.mediaInRoaming),
                    onReport = viewModel::reportUser,
                    onTranscribe = viewModel::transcribe,
                    onCreateTask = {message->taskSource=message;taskDraft=message.text.orEmpty()},
                    onTextAI = if(textAiReady) ({id,action->textAiSelection=id to action}) else null,
                    modifier = Modifier.weight(1f),
                )
            }

            DraftAttachmentStrip(state.draftFiles,state.composerBusy,viewModel::removeDraftFile)
            Composer(
                text = state.composerText,
                canSend = state.canSend,
                onTextChange = viewModel::onComposerChange,
                onSend = viewModel::send,
                onAttach = { pickFile.launch(ATTACHABLE_TYPES) },
                onAttachMedia = {
                    val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                    if (remainingAttachments == 1) pickSingleMedia.launch(request) else pickMedia.launch(request)
                },
                busy = state.composerBusy,
                attachmentCount = state.draftFiles.size,
                onEmoji = { showEmoji = true },
                onVoiceSend = viewModel::sendUncaptionedAttachment,
                onTools = { showTools = true },
                onCloudBox = { showCloudBox = true },
            )
        }
        }
    }
}

/** Типы для системного выбора файла — те же, что принимает сервер. */
private val ATTACHABLE_TYPES = arrayOf(
    "image/jpeg", "image/png", "image/gif", "image/webp", "image/heic",
    "video/mp4", "video/webm",
    "audio/ogg", "audio/mpeg", "audio/mp4", "audio/aac", "audio/webm",
    "application/pdf", "application/zip", "text/plain",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
)

/**
 * Открытие файла внешним приложением.
 *
 * Через FileProvider: прямой путь file:// запрещён начиная с Android 7,
 * а временное разрешение на чтение выдаётся только открывающему приложению.
 */
private fun openFile(context: android.content.Context, file: File, mimeType: String): Boolean {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

@Composable
private fun MessageList(
    messages: List<Message>,
    currentUserId: UserId?,
    senderNames: Map<UserId, String>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onRetry: (Message) -> Unit,
    onReaction: (Message, String) -> Unit,
    onOpenAttachment: (Attachment) -> Unit,
    loadImage: suspend (Attachment) -> File?,
    autoPhotos: Boolean,
    autoVideos: Boolean,
    autoVoice: Boolean,
    onReport: suspend (String,String) -> String,
    onTranscribe: suspend (String) -> String,
    onCreateTask: (Message) -> Unit,
    onTextAI: ((String,String)->Unit)?=null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val voiceQueue = rememberVoiceQueue()
    LaunchedEffect(messages) {
        voiceQueue.retain(messages.filterNot { it.isDeleted }.flatMap { it.attachments }.map { it.id.value }.toSet())
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        // Список уже отсортирован от новых к старым, поэтому переворот
        // ставит свежие сообщения внизу экрана.
        reverseLayout = true,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 8.dp,
            vertical = 8.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        itemsIndexed(
            items = messages,
            // Ключ — клиентский идентификатор, а не серверный: он не
            // меняется при подтверждении отправки, поэтому Compose
            // не пересоздаёт элемент и не теряет его состояние.
            key = { _, message -> message.clientMsgId.value },
        ) { index, message ->
            if (message.type == MessageType.SYSTEM) {
                SystemLine(SystemEventFormatter.text(message.system))
                return@itemsIndexed
            }

            val isOutgoing = currentUserId != null && message.senderId == currentUserId

            val older = messages.getOrNull(index + 1)
            val zone = java.time.ZoneId.systemDefault()
            val startsDay = older == null || older.createdAt.atZone(zone).toLocalDate() != message.createdAt.atZone(zone).toLocalDate()
            val grouped = !startsDay && older.senderId == message.senderId && older.type != MessageType.SYSTEM &&
                java.time.Duration.between(older.createdAt, message.createdAt).seconds in 0..300
            var actions by remember(message.clientMsgId) { mutableStateOf(false) }
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start,
            ) {
                if (startsDay) {
                    Surface(modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp),
                        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)) {
                        Text(TimeFormatters.dateSeparator(message.createdAt), modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    }
                }
                if(message.historyOrigin!=null) {
                    Text(if(message.historyOrigin=="legacy") "Перенесено из старой истории" else "Восстановлено из архива",
                        style=MaterialTheme.typography.labelSmall, color=MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier=Modifier.padding(horizontal=8.dp, vertical=3.dp))
                }
                MessageBubble(
                    modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { actions = true }),
                    isGroupedWithPrevious = grouped,
                    backgroundColor = if(isOutgoing) chatMessageColors().outgoing else chatMessageColors().incoming,
                    foregroundColor = chatMessageColors().ink,
                    textSize = LocalChatAppearance.current.messageTextSize,
                    mediaContent = if (message.attachments.isEmpty()) null else { {
                        message.attachments.filterNot { it.mimeType.startsWith("audio/") }.forEach { attachment ->
                            if (attachment.isImage) {
                                ImageAttachment(attachment, loadImage, autoPhotos, onClick = { onOpenAttachment(attachment) })
                            } else {
                                PrefetchAttachment(attachment,autoVideos && attachment.isVideo,loadImage)
                                FileAttachment(attachment, onClick = { onOpenAttachment(attachment) })
                            }
                            Spacer(Modifier.size(3.dp))
                        }
                        message.attachments.filter {it.mimeType.startsWith("audio/")}.forEach { attachment ->
                            VoicePlayback(attachment.id.value,load={loadImage(attachment)},durationMs=attachment.durationMs,
                                queue = voiceQueue, autoDownload = autoVoice, cached = attachment.localUri,
                                localSpeech = !message.isDeleted && message.syncStatus == SyncStatus.SYNCED && message.historyOrigin == null,
                                transcribe=if(message.syncStatus==SyncStatus.SYNCED && message.historyOrigin==null && !message.id.value.startsWith("e2ee-")) ({onTranscribe(attachment.id.value)}) else null)
                            UploadState(attachment)
                        }
                    } },
                    text = message.text,
                    isOutgoing = isOutgoing,
                    timeLabel = TimeFormatters.messageTime(message.createdAt),
                    deliveryStatus = message.deliveryStatus,
                    senderName = if (isOutgoing) null else senderNames[message.senderId],
                    replyTo = message.replyTo,
                    reactionIcon = { emoji ->
                        VectorReaction(emoji, 20.dp) { Text(emoji, style = MaterialTheme.typography.labelMedium) }
                    },
                    reactions = message.reactions.map {
                        ReactionChipData(it.emoji, it.count, it.reactedByMe)
                    },
                    isEdited = message.isEdited,
                    isDeleted = message.isDeleted,
                    isPinned = message.isPinned,
                    onReactionClick = { onReaction(message, it) },
                )

                if (message.canRetry) {
                    com.mango.core.designsystem.component.MangoTextButton(
                        text = "Отправить снова",
                        onClick = { onRetry(message) },
                    )
                }
                if (!message.isDeleted && message.syncStatus == SyncStatus.SYNCED) {
                    var showReport by remember(message.id) { mutableStateOf(false) }
                    if(showReport) ReportDialog(onDismiss={showReport=false},onSend={reason -> onReport(message.senderId.value,reason)})
                    var showReactions by remember(message.id) { mutableStateOf(false) }
                    if (showReactions) EmojiPicker("Реакция", reactionEmojis, onPick = {
                        onReaction(message, it); showReactions = false
                    }, onDismiss = { showReactions = false })
                    androidx.compose.material3.DropdownMenu(expanded = actions, onDismissRequest = { actions = false }, shape = RoundedCornerShape(20.dp)) {
                        if(message.historyOrigin==null && !message.id.value.startsWith("e2ee-")) androidx.compose.material3.DropdownMenuItem(text={Text("Создать задачу")},onClick={actions=false;onCreateTask(message)})
                        if(message.historyOrigin==null && !message.id.value.startsWith("e2ee-") && onTextAI!=null && message.syncStatus==SyncStatus.SYNCED && !message.text.isNullOrBlank()) {
                            androidx.compose.material3.DropdownMenuItem(text={Text("Перевести с ИИ")},onClick={actions=false;onTextAI(message.id.value,"translate")})
                            androidx.compose.material3.DropdownMenuItem(text={Text("Предложить ответ с ИИ")},onClick={actions=false;onTextAI(message.id.value,"reply")})
                        }

                        if(message.historyOrigin==null && !message.id.value.startsWith("e2ee-")) androidx.compose.material3.DropdownMenuItem(text = { Text("\u0420\u0435\u0430\u043a\u0446\u0438\u044f") }, onClick = { actions = false; showReactions = true })
                        if (!message.text.isNullOrBlank()) {
                            androidx.compose.material3.DropdownMenuItem(text = { Text("\u041a\u043e\u043f\u0438\u0440\u043e\u0432\u0430\u0442\u044c") }, onClick = {
                                message.text?.let { com.mango.messenger.ChatDevicePrivacy.copy(context, it) }
                                actions = false
                            })
                        }
                        if (!isOutgoing) {
                            androidx.compose.material3.DropdownMenuItem(text = { Text("\u041f\u043e\u0436\u0430\u043b\u043e\u0432\u0430\u0442\u044c\u0441\u044f") }, onClick = { actions = false; showReport = true })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp),
    )
}

/**
 * Превью картинки.
 *
 * Своя картинка показывается сразу из локального файла; чужая
 * скачивается по временной ссылке один раз и дальше берётся с диска.
 */
@Composable
internal fun ImageAttachment(
    attachment: Attachment,
    loadImage: suspend (Attachment) -> File?,
    autoDownload: Boolean,
    onClick: () -> Unit,
) {
    var file by remember(attachment.id) { mutableStateOf(attachment.localUri?.let(::File)?.takeIf { it.isFile }) }
    var failed by remember(attachment.id) { mutableStateOf(false) }
    var manual by remember(attachment.id) { mutableStateOf(false) }
    var loading by remember(attachment.id) { mutableStateOf(false) }
    var retry by remember(attachment.id) { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(attachment.id,autoDownload,manual,retry) {
        if (file == null && (autoDownload || manual)) {
            loading=true;failed=false
            try { file = loadImage(attachment); failed = file == null }
            finally {loading=false}
        }
    }

    val ratio = if ((attachment.width ?: 0) > 0 && (attachment.height ?: 0) > 0) {
        (attachment.width!!.toFloat() / attachment.height!!).coerceIn(0.5f, 2f)
    } else {
        4f / 3f
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .width(280.dp)
            .aspectRatio(ratio)
            .clip(MaterialTheme.shapes.large)
            .clickable(enabled = !loading) {if(file!=null)onClick() else {manual=true;retry++}},
    ) {
        Box(contentAlignment = Alignment.Center) {
            when {
                file != null && attachment.isGifAttachment() -> {
                    val source = requireNotNull(file)
                    LiveGif(source,Modifier.fillMaxSize(),load={source.inputStream().use { it.readLiveBytes() }}) {
                        Text("Предпросмотр GIF недоступен", style = MaterialTheme.typography.bodySmall)
                    }
                }
                file != null -> AsyncImage(
                    model = file,
                    contentDescription = attachment.fileName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                loading -> CircularProgressIndicator(Modifier.size(32.dp))
                else -> Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.padding(16.dp)) {
                    Icon(Icons.Outlined.Image,contentDescription=null)
                    Text(if(failed) "Не удалось загрузить. Нажмите ещё раз" else "Нажмите, чтобы загрузить фото",
                        textAlign=TextAlign.Center,style=MaterialTheme.typography.bodySmall)
                }
            }
            UploadState(attachment, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun PrefetchAttachment(attachment:Attachment,enabled:Boolean,load:suspend(Attachment)->File?) {
    LaunchedEffect(attachment.id,enabled) {
        if(enabled && attachment.localUri?.let {File(it).isFile} != true) load(attachment)
    }
}

@Composable
internal fun FileAttachment(attachment: Attachment, onClick: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .widthIn(max = 280.dp)
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = attachment.fileName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = FileSizeFormatter.format(attachment.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            UploadState(attachment)
        }
    }
}

/** Прогресс загрузки и отказ — общие для картинок и файлов. */
@Composable
private fun UploadState(attachment: Attachment, modifier: Modifier = Modifier) {
    when {
        attachment.syncStatus == SyncStatus.FAILED -> Text(
            text = "Файл не загружен",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = modifier.padding(4.dp),
        )
        attachment.isUploading -> LinearProgressIndicator(
            progress = { attachment.uploadProgress ?: 0f },
            modifier = modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .heightIn(min = 4.dp),
        )
    }
}

@Composable
private fun Composer(
    text: String, canSend: Boolean, onTextChange: (String) -> Unit,
    onSend: () -> Unit, onAttach: () -> Unit, onAttachMedia: () -> Unit,
    onEmoji: () -> Unit, busy: Boolean, attachmentCount: Int,
    onVoiceSend: suspend (android.net.Uri) -> Boolean,
    onTools: () -> Unit,
    onCloudBox: () -> Unit,
) {
        var attachMenu by remember { mutableStateOf(false) }
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val hasAttachments = attachmentCount > 0
        if (attachMenu) AttachmentPickerSheet(
            selectedCount = attachmentCount,
            onMedia = { attachMenu = false; onAttachMedia() },
            onFile = { attachMenu = false; onAttach() },
            onTools = { attachMenu = false; onTools() },
            onCloudBox = { attachMenu = false; onCloudBox() },
            onDismiss = { attachMenu = false },
        )
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=10.dp,vertical=8.dp)) {
            VoiceComposer(onSend = onVoiceSend, showRecordButton = text.isBlank() && !hasAttachments && !busy) {
              Surface(modifier=Modifier.weight(1f),shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.surface.copy(alpha=.86f)) {
               Row(verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick = { keyboard?.hide(); attachMenu = true }, enabled = !busy) {
                    Icon(Icons.Outlined.AttachFile, "Прикрепить")
                }
                androidx.compose.foundation.text.BasicTextField(value = text, onValueChange = onTextChange, enabled=!busy,
                    modifier = Modifier.weight(1f).heightIn(min=48.dp).padding(vertical = 13.dp), maxLines = 5,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { inner -> Box { if(text.isEmpty()) Text("Сообщение", color = MaterialTheme.colorScheme.onSurfaceVariant);inner() } })
                IconButton(onClick = onTools) { Icon(androidx.compose.material.icons.Icons.Outlined.AutoAwesome, "Помощь ИИ и задачи", tint=MaterialTheme.colorScheme.primary) }
                IconButton(onClick = onEmoji,enabled=!busy) { Icon(Icons.Outlined.EmojiEmotions, "Эмоджи") }
               }
              }
                if(text.isNotBlank() || hasAttachments || busy) androidx.compose.material3.FilledIconButton(onClick = onSend, enabled = canSend, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Отправить")
                }
            }
        }
}
