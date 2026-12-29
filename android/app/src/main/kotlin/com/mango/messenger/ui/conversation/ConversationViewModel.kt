package com.mango.messenger.ui.conversation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mango.core.common.Outcome
import com.mango.core.data.repository.ConversationRepository
import com.mango.core.data.repository.MessageRepository
import com.mango.core.data.repository.SyncStatusRepository
import com.mango.core.data.repository.UserRepository
import com.mango.core.model.Conversation
import com.mango.core.model.ConversationId
import com.mango.core.model.Message
import com.mango.core.model.UserId
import com.mango.messenger.navigation.Routes
import com.mango.messenger.ui.tasks.toUserMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

data class ConversationUiState(
    val conversationId: String = "",
    val title: String = "",
    val messages: List<Message> = emptyList(),
    val conversation: Conversation? = null,
    val currentUserId: UserId? = null,
    val composerText: String = "",
    internal val draftFiles: List<SelectedAttachment> = emptyList(),
    val composerBusy: Boolean = false,
    val isLoadingHistory: Boolean = false,
    val pendingOperations: Int = 0,
    /** Имена участников — подписи к чужим сообщениям в группе. */
    val memberNames: Map<UserId, String> = emptyMap(),
) {
    val isGroup: Boolean get() = conversation?.type == com.mango.core.model.ConversationType.GROUP

    val isEmpty: Boolean get() = messages.isEmpty() && !isLoadingHistory
    val canSend: Boolean get() = !composerBusy && (composerText.isNotBlank() || draftFiles.isNotEmpty())

    /** Есть ли неотправленное — показывается в заголовке. */
    val hasUnsent: Boolean get() = pendingOperations > 0
}

internal fun ConversationUiState.visibleReadSequence(visibleKeys: List<String>, canRead: Boolean): Long? {
    val chat = conversation ?: return null
    if (!canRead || chat.e2eeRequired || visibleKeys.isEmpty()) return null
    val latest = messages.firstOrNull { it.seq != null } ?: return null
    if (latest.clientMsgId.value !in visibleKeys) return null
    return latest.seq?.takeIf { it > chat.lastReadSeq }
}

sealed interface ConversationEvent {
    data class Message(val text: String) : ConversationEvent

    /** Файл скачан — экран открывает его подходящим приложением. */
    data class OpenFile(val file: java.io.File, val mimeType: String) : ConversationEvent
}

@HiltViewModel
class ConversationViewModel @Inject constructor(
    private val accountFeatures: com.mango.core.network.AccountFeaturesRemote,
    private val messagingRemote: com.mango.core.network.MessagingRemoteDataSource,
    private val eventApplier: com.mango.core.sync.EventApplier,
    private val savedStateHandle: SavedStateHandle,
    private val messageRepository: MessageRepository,
    private val conversationRepository: ConversationRepository,
    private val userRepository: UserRepository,
    syncStatusRepository: SyncStatusRepository,
    settingsStore: com.mango.core.datastore.SettingsStore,
    private val tasks: com.mango.core.data.repository.TaskRepository,
    private val encrypted: com.mango.core.data.e2ee.EncryptedChatRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val applicationContext: android.content.Context,
) : ViewModel() {
    val appearance = settingsStore.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.mango.core.datastore.UserSettings())


    suspend fun textAiAvailable():Boolean = !encrypted.required(conversationId.value) && (accountFeatures.textAiStatus() as? Outcome.Success)?.value?.text == true
    suspend fun textAi(request:com.mango.core.network.TextAiRequest):String {
        check(!encrypted.required(conversationId.value)) { "Серверный ИИ не получает защищённую переписку" }
        return when(val result=accountFeatures.textAi(request)) {
        is Outcome.Success -> result.value.text
        is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
    }

    }

    suspend fun imageAiAvailable():Boolean = when(val result=accountFeatures.imageAiStatus()) {
        is Outcome.Success -> result.value.enabled
        is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
    }
    private fun <T> featureValue(result:Outcome<T>):T = when(result) {
        is Outcome.Success -> result.value
        is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
    }
    suspend fun personalStickers()=featureValue(accountFeatures.stickers()).items
    suspend fun stickerImage(id:String,thumbnail:Boolean)=featureValue(accountFeatures.stickerImage(id,thumbnail))
    suspend fun saveSticker(id:String,title:String,image:String){featureValue(accountFeatures.saveSticker(id,title,image))}
    suspend fun deleteSticker(id:String){featureValue(accountFeatures.deleteSticker(id))}
    suspend fun generateImage(id:String,prompt:String):String = when(val result=accountFeatures.generateImage(id,prompt)) {
        is Outcome.Success -> result.value.image
        is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
    }
    suspend fun reportUser(target:String,reason:String):String = when(val result=accountFeatures.report(target,reason)) {
        is Outcome.Success -> result.value.id
        is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
    }
    suspend fun transcribe(id:String):String {
        check(!encrypted.required(conversationId.value)) { "Серверная расшифровка отключена в защищённом чате" }
        return when(val result=accountFeatures.transcript(id)) {
        is Outcome.Success -> result.value.text
        is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
    }

    }

    private val conversationId: ConversationId = ConversationId(
        savedStateHandle.get<String>(Routes.ARG_CONVERSATION_ID).orEmpty(),
    )

    suspend fun createChatTask(title: String, description: String, shared: Boolean, source: Message?): String {
        check(!encrypted.required(conversationId.value)) { "Задача из защищённого чата не будет отправлена на сервер" }
        val linked = source?.takeIf { shared && it.syncStatus == com.mango.core.model.SyncStatus.SYNCED }
        val draft = com.mango.core.data.repository.NewTaskDraft(
            title = title, description = description,
            conversationId = if (shared) conversationId else null,
            sourceMessageId = linked?.id,
            sourceSenderName = linked?.let { uiState.value.memberNames[it.senderId] ?: "Участник чата" },
            sourceTextSnapshot = linked?.text,
        )
        return when (val result = tasks.create(draft)) {
            is Outcome.Success -> result.value.value
            is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
        }
    }

    private val composerText = MutableStateFlow(savedStateHandle.get<String>("composerText").orEmpty())
    private val draftFiles = MutableStateFlow(restoreDraftAttachments(savedStateHandle.get<ArrayList<String>>("draftFiles").orEmpty()))
    private fun persistDraft() {
        savedStateHandle["composerText"] = composerText.value
        savedStateHandle["draftFiles"] = ArrayList(draftFiles.value.map { org.json.JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("mime", it.mime).put("size", it.size).toString() })
    }
    private val composerBusy = MutableStateFlow(false)
    private val reacting = mutableSetOf<String>()
    fun react(message: Message, emoji: String) {
        val key = "${message.id.value}:$emoji"
        if (!reacting.add(key)) return
        viewModelScope.launch {
            try {
                if (encrypted.required(conversationId.value)) {
                    _events.emit(ConversationEvent.Message("Реакции в защищённом формате ещё не подключены")); return@launch
                }
                val add = message.reactions.none { it.emoji == emoji && it.reactedByMe }
                when (val result = messagingRemote.react(message.id.value, emoji, add)) {
                    is Outcome.Success -> eventApplier.applyServerMessage(result.value)
                    is Outcome.Failure -> _events.emit(ConversationEvent.Message(result.error.toUserMessage()))
                }
            } finally { reacting.remove(key) }
        }
    }
    // The dialog owns cancellation and results. Do not retain a query when leaving the chat.
    internal suspend fun findMessages(spec: FindSpec, before: Long?): FindPage {
        val state = uiState.value
        val id = conversationId.value
        val owner = checkNotNull(state.currentUserId) { "Дождитесь загрузки чата" }
        val chat = checkNotNull(state.conversation) { "Чат недоступен" }
        if (chat.e2eeRequired || encrypted.required(id)) return state.findLoaded(spec)
        check(uiState.value.currentUserId == owner && uiState.value.conversation?.e2eeRequired == false) {
            "Чат изменился. Откройте поиск заново"
        }
        // Search endpoints only index the body. Use an independent history page for file names.
        val response = if (spec.useTextIndex) messagingRemote.searchMessages(id, spec.query, before)
            else messagingRemote.messages(id, beforeSeq = before, limit = 50)
        val current = uiState.value
        check(current.currentUserId == owner && current.conversation != null) { "Чат недоступен" }
        if (current.conversation.e2eeRequired || encrypted.required(id)) return current.findLoaded(spec)
        val page = featureValue(response).items
        val deleted = current.messages.filter { it.deletedAt != null }.map { it.id.value }.toSet()
        val hits = page.asSequence().filter {
            it.conversationId == id && it.deletedAt == null && it.id !in deleted
        }.map { m ->
            FoundMessage(m.id, m.senderName, m.body.orEmpty(), m.createdAt, m.type == "VOICE",
                m.attachments.map { FoundFile(it.fileName, it.mimeType) })
        }.filter { spec.matches(it) }.toList()
        val next = page.minOfOrNull { it.seq }?.takeIf {
            page.size == 50 && it > 1 && (before == null || it < before)
        }
        return FindPage(hits, next, checked = page.size)
    }

    private val isLoadingHistory = MutableStateFlow(false)
    private val historyLimit = MutableStateFlow(200)
    private var historyJob: kotlinx.coroutines.Job? = null
    private var historyEnd = false

    private val _events = MutableSharedFlow<ConversationEvent>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: Flow<ConversationEvent> = _events.asSharedFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<ConversationUiState> = combine(
        historyLimit.flatMapLatest { limit ->
            messageRepository.observeRecentMessages(conversationId, limit)
        },
        conversationRepository.observeConversation(conversationId),
        userRepository.observeCurrentUser(),
        combine(composerText, draftFiles, composerBusy) { text, files, busy -> DraftComposer(text, files, busy) },
        combine(
            isLoadingHistory,
            syncStatusRepository.observeSnapshot(),
            conversationRepository.observeMembersWithRoles(conversationId),
        ) { loading, sync, members ->
            Triple(loading, sync.pendingOperations, members.associate { it.user.id to it.user.displayName })
        },
    ) { messages, conversation, currentUser, text, (loading, pending, names) ->
        ConversationUiState(
            conversationId = conversationId.value,
            title = conversation?.title ?: "Переписка",
            messages = messages,
            conversation = conversation,
            currentUserId = currentUser?.id,
            composerText = text.text,
            draftFiles = text.files,
            composerBusy = text.busy,
            isLoadingHistory = loading,
            pendingOperations = pending,
            memberNames = names,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ConversationUiState(conversationId = conversationId.value),
    )

    init {
        loadHistory()
        loadMembers()
    }

    fun onComposerChange(value: String) {
        if (!composerBusy.value) { composerText.value = value; persistDraft() }
    }

    /**
     * Отправка.
     *
     * Поле очищается сразу, не дожидаясь ответа сервера: сообщение уже
     * сохранено локально и уедет само. Ожидание здесь означало бы, что
     * в офлайне набранный текст «зависает» в поле.
     */
    fun addDraftFiles(uris: List<android.net.Uri>) {
        if (composerBusy.value || uris.isEmpty()) return
        val added=uris.distinct().filter { uri -> draftFiles.value.none { it.uri==uri } }
        if (draftFiles.value.size+added.size>20) {
            _events.tryEmit(ConversationEvent.Message("Можно прикрепить до 20 файлов"));return
        }
        composerBusy.value=true
        viewModelScope.launch {
            try {
                val items=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    added.map { uri ->
                        val resolver=applicationContext.contentResolver
                        runCatching { resolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        val metadata=resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME,android.provider.OpenableColumns.SIZE),null,null,null)?.use {
                            if(it.moveToFirst()) (it.getString(0) ?: "Файл") to if(it.isNull(1)) null else it.getLong(1) else null
                        }
                        SelectedAttachment(uri,metadata?.first ?: "Файл",resolver.getType(uri) ?: "application/octet-stream",metadata?.second)
                    }
                }
                draftFiles.value=draftFiles.value+items;persistDraft()
            } catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){_events.emit(ConversationEvent.Message("Не удалось прочитать выбранные файлы"))}
            finally {composerBusy.value=false}
        }
    }
    fun removeDraftFile(uri:android.net.Uri) {
        if(!composerBusy.value) { draftFiles.value=draftFiles.value.filter {it.uri!=uri};persistDraft() }
    }
    fun send() {
        if(composerBusy.value)return
        val text=composerText.value.trim()
        val files=draftFiles.value
        if(text.isEmpty()&&files.isEmpty())return
        composerBusy.value=true
        viewModelScope.launch {
            try {
                val result=if(files.isEmpty())messageRepository.sendText(conversationId,text)
                    else messageRepository.sendAttachments(conversationId,files.map {it.uri},text.takeIf {it.isNotBlank()})
                when(result) {
                    is Outcome.Success -> {
                        composerText.value="";draftFiles.value=emptyList();persistDraft()
                        com.mango.core.sync.SyncWorker.enqueueAfterCurrent(androidx.work.WorkManager.getInstance(applicationContext))
                    }
                    is Outcome.Failure -> _events.emit(ConversationEvent.Message(result.error.toUserMessage()))
                }
            } finally {composerBusy.value=false}
        }
    }

    /**
     * Отправка файла.
     *
     * Подпись берётся из поля ввода: так привычнее, чем отдельный диалог,
     * и набранный текст не теряется.
     */
    fun sendAttachment(uri: android.net.Uri) {
        val caption = composerText.value.trim().takeIf { it.isNotEmpty() }
        composerText.value = ""
        viewModelScope.launch {
            when (val result = messageRepository.sendAttachment(conversationId, uri, caption)) {
                is Outcome.Success -> Unit
                is Outcome.Failure -> {
                    caption?.let { composerText.value = it }
                    _events.emit(ConversationEvent.Message(result.error.toUserMessage()))
                }
            }
        }
    }

    fun sendSticker(uri: android.net.Uri) {
        viewModelScope.launch { sendUncaptionedAttachment(uri) }
    }

    suspend fun sendUncaptionedAttachment(uri: android.net.Uri): Boolean = when (val result = messageRepository.sendAttachment(conversationId, uri, null)) {
        is Outcome.Success -> true
        is Outcome.Failure -> { _events.emit(ConversationEvent.Message(result.error.toUserMessage())); false }
    }

    /** Файл картинки для превью: свой — сразу, чужой — после скачивания. */
    // One active download per conversation; an explicit tap can reuse a completed prefetch.
    private val mediaDownloadMutex = Mutex()
    suspend fun imageFile(attachment: com.mango.core.model.Attachment): java.io.File? = mediaDownloadMutex.withLock {
        when (val result = messageRepository.attachmentFile(attachment.id)) {
            is Outcome.Success -> result.value
            is Outcome.Failure -> null
        }
    }

    fun openAttachment(attachment: com.mango.core.model.Attachment) {
        viewModelScope.launch {
            when (val result = mediaDownloadMutex.withLock { messageRepository.attachmentFile(attachment.id) }) {
                is Outcome.Success -> _events.emit(ConversationEvent.OpenFile(result.value, attachment.mimeType))
                is Outcome.Failure -> _events.emit(ConversationEvent.Message(result.error.toUserMessage()))
            }
        }
    }

    fun retry(message: Message) {
        viewModelScope.launch {
            messageRepository.retry(message.clientMsgId)
        }
    }

    /** Keep the visible sequence captured by the lifecycle-bound caller, even if a new message just arrived. */
    suspend fun markRead(visibleSeq: Long) {
        if (encrypted.required(conversationId.value)) return
        val chat = uiState.value.conversation ?: return
        if (!chat.e2eeRequired && visibleSeq > chat.lastReadSeq) conversationRepository.markRead(conversationId, visibleSeq)
    }

    /** Догрузка более ранних сообщений при прокрутке вверх. */
    fun loadOlder() {
        if (historyJob?.isActive == true || historyEnd) return
        val oldest = uiState.value.messages.mapNotNull { it.seq }.minOrNull() ?: return
        // Expand the Room subscription too: fetching older rows alone leaves
        // them outside the fixed 200-row window. This also works offline.
        historyLimit.value += 100
        loadHistory(beforeSeq = oldest)
    }

    private fun loadHistory(beforeSeq: Long? = null) {
        if (historyJob?.isActive == true) return
        historyJob = viewModelScope.launch {
            isLoadingHistory.value = true
            try {
                val result = messageRepository.loadHistory(conversationId, beforeSeq)
                if (beforeSeq != null && result is Outcome.Success && result.value == 0) {
                    historyEnd = true
                }
                if (result is Outcome.Failure) {
                    // Отсутствие сети не повод показывать ошибку: история
                    // уже есть локально, и экран остаётся рабочим.
                    if (result.error !is com.mango.core.common.AppError.Network) {
                        _events.emit(ConversationEvent.Message(result.error.toUserMessage()))
                    }
                }
            } finally {
                isLoadingHistory.value = false
            }
        }
    }

    suspend fun prepareEncryption(): String { encrypted.enroll(); return encrypted.verificationCard() }
    suspend fun localEncryptionCard(): String = encrypted.verificationCard()
    suspend fun confirmEncryptionDevice(card: String, fingerprint: String) = encrypted.confirmDevice(card, fingerprint.trim().lowercase())
    suspend fun activateEncryption() { encrypted.activate(conversationId.value); loadHistory() }
    suspend fun exportEncryptedHistory() = encrypted.exportHistory()
    suspend fun restoreEncryptedHistory(text:String,key:String) = encrypted.restoreHistory(text,key)
    suspend fun recoveredAttachment(group:String,id:String) = encrypted.restoredAttachment(group,id)
    suspend fun recoveredHistory() = encrypted.restoredHistory()
    suspend fun encryptionDevices() = encrypted.groupDevices(conversationId.value)
    suspend fun setEncryptionControllers(controller:String,backups:List<String>) = encrypted.setControllers(conversationId.value,controller,backups)
    suspend fun encryptionAccountDevices() = encrypted.accountDevices()
    suspend fun migrateLegacyHistory() = encrypted.migrateLegacyHistory(conversationId.value)
    suspend fun revokeEncryptionDevice(deviceId:String) = encrypted.revokeDevice(deviceId)
    suspend fun finishEncryptionRevocations() = encrypted.finishRevocations(conversationId.value)
    suspend fun changeEncryptionDevice(id:String,remove:Boolean) = encrypted.changeDevice(conversationId.value,id,remove)
    suspend fun refreshEncryptedChat() {
        if (encrypted.required(conversationId.value)) {
            try { encrypted.sync(conversationId.value) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { /* Keep durable messages and queue; explicit refresh reports errors. */ }
        }
    }

    private fun loadMembers() {
        viewModelScope.launch { conversationRepository.loadMembers(conversationId) }
    }
}
