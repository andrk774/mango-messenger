package com.mango.messenger.ui.chats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mango.core.common.AppError
import com.mango.core.common.Outcome
import com.mango.core.data.repository.ChatOrganizationRepository
import com.mango.core.model.ConversationType
import com.mango.core.network.dto.ChatFolderDto
import com.mango.core.data.repository.ConversationRepository
import com.mango.core.data.repository.SyncSnapshot
import com.mango.core.data.repository.SyncStatusRepository
import com.mango.core.model.Conversation
import com.mango.core.model.ConversationId
import com.mango.core.model.User
import com.mango.core.model.UserId
import com.mango.messenger.ui.tasks.toUserMessage
import com.mango.messenger.ui.tasks.toOnlineOnlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ChatAction { PIN, ARCHIVE, MUTE }

enum class ChatFilter(val label: String) {
    ALL("Все"), UNREAD("Непрочитанные"), ARCHIVE("Архив"), DIRECT("Личные"), GROUPS("Группы"),
    FAVOURITES("Избранное"), RETURN_LATER("Вернуться")
}

internal fun ChatFolderDto.containsChat(chat: Conversation): Boolean {
    val id = chat.id.value
    if (id in exclude) return false
    if (id in include) return true
    return when (rule) {
        "direct" -> chat.type == ConversationType.DIRECT
        "groups" -> chat.type == ConversationType.GROUP
        "unread" -> chat.hasUnread
        "favourites" -> chat.isFavourite
        else -> false
    }
}

internal fun ChatFolderDto.toggle(chat: Conversation): ChatFolderDto {
    val id = chat.id.value
    return if (containsChat(chat)) copy(include = include - id, exclude = if (rule == "manual") exclude - id else exclude + id)
        else copy(include = include + id, exclude = exclude - id)
}

internal fun List<Conversation>.matchingFilter(filter: ChatFilter, searching: Boolean = false): List<Conversation> =
    filter { c ->
        when (filter) {
            ChatFilter.ALL -> !c.isArchived || searching
            ChatFilter.ARCHIVE -> c.isArchived
            ChatFilter.UNREAD -> !c.isArchived && c.hasUnread
            ChatFilter.RETURN_LATER -> !c.isArchived && c.returnLater
            ChatFilter.FAVOURITES -> !c.isArchived && c.isFavourite
            ChatFilter.DIRECT -> !c.isArchived && c.type == ConversationType.DIRECT
            ChatFilter.GROUPS -> !c.isArchived && c.type == ConversationType.GROUP
        }
    }.sortedByDescending { it.isPinned }

private data class ChatSelection(val filter: ChatFilter = ChatFilter.ALL, val folderId: String? = null)

data class ChatsUiState(
    val isLoading: Boolean = true,
    val conversations: List<Conversation> = emptyList(),
    val searchQuery: String = "",
    val filter: ChatFilter = ChatFilter.ALL,
    val folders: List<ChatFolderDto> = emptyList(),
    val folder: ChatFolderDto? = null,
    val archiveCount: Int = 0,
    val unreadCount: Int = 0,
    val sync: SyncSnapshot = SyncSnapshot(0, 0, null),
    val isRefreshing: Boolean = false,
) {
    val isEmpty: Boolean get() = !isLoading && conversations.isEmpty()
}

/** Состояние диалога «новая переписка». */
data class NewChatUiState(
    val isOpen: Boolean = false,
    val query: String = "",
    val results: List<User> = emptyList(),
    val isSearching: Boolean = false,
    val hint: String? = null,
    /** Режим создания группы: выбор нескольких людей и название. */
    val isGroup: Boolean = false,
    val groupTitle: String = "",
    val selected: List<User> = emptyList(),
    val isCreating: Boolean = false,
) {
    val canCreateGroup: Boolean
        get() = isGroup && groupTitle.isNotBlank() && selected.isNotEmpty() && !isCreating
}

sealed interface ChatsEvent {
    data class Message(val text: String) : ChatsEvent
    data class OpenConversation(val id: ConversationId) : ChatsEvent
}

@HiltViewModel
class ChatsViewModel @Inject constructor(
    private val accountFeatures: com.mango.core.network.AccountFeaturesRemote,
    private val conversationRepository: ConversationRepository,
    private val organization: ChatOrganizationRepository,
    syncStatusRepository: SyncStatusRepository,
) : ViewModel() {


    suspend fun textAiAvailable():Boolean = (accountFeatures.textAiStatus() as? Outcome.Success)?.value?.text == true
    suspend fun textAi(request:com.mango.core.network.TextAiRequest):String = when(val result=accountFeatures.textAi(request)) {
        is Outcome.Success -> result.value.text
        is Outcome.Failure -> throw IllegalStateException(result.error.toUserMessage())
    }

    private val selection = MutableStateFlow(ChatSelection())
    private val organizationChanges = mutableSetOf<ConversationId>()
    private var savingFolder = false
    private val favouriteChanges = mutableSetOf<String>()
    private val reminderChanges = mutableSetOf<ConversationId>()

    suspend fun refreshFolders() {
        organization.refreshFolders()
    }

    fun onFilterChange(value: ChatFilter) { selection.value = selection.value.copy(filter = value) }

    fun onFolderChange(folder: ChatFolderDto?) { selection.value = ChatSelection(folderId = folder?.id) }

    fun organize(chat: Conversation, action: ChatAction) {
        if (!organizationChanges.add(chat.id)) return
        viewModelScope.launch {
            try {
                val result = when (action) {
                    ChatAction.PIN -> organization.organize(chat.id, pinned = !chat.isPinned)
                    ChatAction.ARCHIVE -> organization.organize(chat.id, archived = !chat.isArchived)
                    ChatAction.MUTE -> conversationRepository.setMuted(chat.id, !chat.isMuted)
                }
                val text = when {
                    result is Outcome.Failure -> result.error.toOnlineOnlyMessage()
                    action == ChatAction.MUTE -> if (chat.isMuted) "Уведомления включены" else "Уведомления отключены"
                    action == ChatAction.PIN -> if (chat.isPinned) "Чат откреплён" else "Чат закреплён"
                    chat.isArchived -> "Чат возвращён из архива"
                    else -> "Чат в архиве"
                }
                _events.emit(ChatsEvent.Message(text))
            } finally {
                organizationChanges.remove(chat.id)
            }
        }
    }

    fun saveFolder(folder: ChatFolderDto, delete: Boolean, selectAfter: Boolean) {
        if (savingFolder) {
            _events.tryEmit(ChatsEvent.Message("Дождитесь сохранения папки"))
            return
        }
        savingFolder = true
        viewModelScope.launch {
            try {
                val message = when (val result = organization.saveFolder(folder, delete)) {
                    is Outcome.Failure -> if (result.error is AppError.Conflict) {
                        organization.refreshFolders()
                        "Папка изменилась или уже существует. Проверьте список и повторите."
                    } else result.error.toOnlineOnlyMessage()
                    is Outcome.Success -> {
                        if (delete && selection.value.folderId == folder.id) onFolderChange(null)
                        if (!delete && selectAfter) onFolderChange(folder)
                        if (delete) "Папка удалена, чаты сохранены" else "Папка сохранена"
                    }
                }
                _events.emit(ChatsEvent.Message(message))
            } finally {
                savingFolder = false
            }
        }
    }

    fun toggleReturnLater(conversation: Conversation) {
        val id = conversation.id
        if (!reminderChanges.add(id)) return
        viewModelScope.launch {
            try {
                val enabled = !conversation.returnLater
                val result = conversationRepository.setReturnLater(id, enabled)
                val text = when (result) {
                    is Outcome.Failure -> result.error.toOnlineOnlyMessage()
                    is Outcome.Success -> if (enabled) "Напоминание видно только вам. Статус прочтения сохранён."
                        else "Напоминание снято"
                }
                _events.emit(ChatsEvent.Message(text))
            } finally {
                reminderChanges.remove(id)
            }
        }
    }

    fun toggleFavourite(conversation: Conversation) {
        if (!favouriteChanges.add(conversation.id.value)) return
        viewModelScope.launch {
            try {
                val result = conversationRepository.setFavourite(conversation.id, !conversation.isFavourite)
                if (result is Outcome.Failure) _events.emit(ChatsEvent.Message(result.error.toOnlineOnlyMessage()))
            } finally { favouriteChanges.remove(conversation.id.value) }
        }
    }

    private val searchQuery = MutableStateFlow("")
    val searchInput: StateFlow<String> = searchQuery
    private val isRefreshing = MutableStateFlow(false)

    private val _newChat = MutableStateFlow(NewChatUiState())
    val newChat: StateFlow<NewChatUiState> = _newChat

    private val _events = MutableSharedFlow<ChatsEvent>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: Flow<ChatsEvent> = _events.asSharedFlow()

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val uiState: StateFlow<ChatsUiState> = combine(
        conversationRepository.observeConversations(),
        searchQuery.debounce(150),
        syncStatusRepository.observeSnapshot(),
        isRefreshing,
        combine(selection, organization.folders()) { active, folders -> active to folders },
    ) { conversations, query, sync, refreshing, (active, folders) ->
        val folder = folders.find { it.id == active.folderId }
        val scoped = if (folder == null) conversations else conversations.filter { folder.containsChat(it) }
        ChatsUiState(
            isLoading = false,
            conversations = scoped.filterByQuery(query).matchingFilter(active.filter, searching = query.isNotBlank()),
            filter = active.filter,
            archiveCount = scoped.count { it.isArchived },
            unreadCount = scoped.count { !it.isArchived && it.hasUnread },
            folders = folders,
            folder = folder,
            searchQuery = query,
            sync = sync,
            isRefreshing = refreshing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatsUiState(),
    )

    init {
        refresh()
    }

    fun onSearchQueryChange(query: String) {
        searchQuery.value = query
    }

    /**
     * Обновление списка с сервера.
     *
     * Интерфейс при этом не блокируется: он подписан на Room и уже
     * показывает то, что есть локально. Сбой сети здесь не ошибка —
     * просто данные остались прежними.
     */
    fun refresh() {
        if (isRefreshing.value) return
        isRefreshing.value = true
        viewModelScope.launch {
            launch { refreshFolders() }
            try {
                val result = conversationRepository.refresh()
                if (result is Outcome.Failure && result.error !is AppError.Network) {
                    _events.emit(ChatsEvent.Message(result.error.toUserMessage()))
                }
            } finally {
                isRefreshing.value = false
            }
        }
    }

    // ───────────────────────── новая переписка ─────────────────────────

    fun openNewChat() {
        _newChat.value = NewChatUiState(isOpen = true)
    }

    fun closeNewChat() {
        _newChat.value = NewChatUiState()
    }

    fun onPeopleQueryChange(query: String) {
        _newChat.value = _newChat.value.copy(query = query, hint = null)
        if (query.trim().length < MIN_SEARCH_LENGTH) {
            _newChat.value = _newChat.value.copy(results = emptyList())
            return
        }
        searchPeople(query.trim())
    }

    private fun searchPeople(query: String) {
        viewModelScope.launch {
            _newChat.value = _newChat.value.copy(isSearching = true)
            try {
                when (val result = conversationRepository.searchPeople(query)) {
                    is Outcome.Success -> _newChat.value = _newChat.value.copy(
                        results = result.value,
                        hint = if (result.value.isEmpty()) "Никого не найдено" else null,
                    )

                    is Outcome.Failure -> _newChat.value = _newChat.value.copy(
                        results = emptyList(),
                        hint = result.error.toUserMessage(),
                    )
                }
            } finally {
                _newChat.value = _newChat.value.copy(isSearching = false)
            }
        }
    }

    /**
     * Открывает переписку с выбранным человеком.
     *
     * Требует сети: личный чат создаёт сервер, потому что только он может
     * гарантировать, что второго такого чата не появится.
     */
    fun startChatWith(userId: UserId) {
        viewModelScope.launch {
            when (val result = conversationRepository.openDirect(userId)) {
                is Outcome.Success -> {
                    closeNewChat()
                    _events.emit(ChatsEvent.OpenConversation(result.value))
                }

                is Outcome.Failure -> _newChat.value = _newChat.value.copy(
                    hint = result.error.toOnlineOnlyMessage(),
                )
            }
        }
    }

    // ─────────────────────────── новая группа ───────────────────────────

    fun toggleGroupMode() {
        val current = _newChat.value
        _newChat.value = current.copy(isGroup = !current.isGroup, selected = emptyList(), hint = null)
    }

    fun onGroupTitleChange(title: String) {
        _newChat.value = _newChat.value.copy(groupTitle = title.take(128))
    }

    fun toggleSelected(user: User) {
        val current = _newChat.value
        val selected = if (current.selected.any { it.id == user.id }) {
            current.selected.filterNot { it.id == user.id }
        } else {
            current.selected + user
        }
        _newChat.value = current.copy(selected = selected)
    }

    /** Группу создаёт сервер: только он назначает владельца и проверяет участников. */
    fun createGroup() {
        val state = _newChat.value
        if (!state.canCreateGroup) return
        viewModelScope.launch {
            _newChat.value = state.copy(isCreating = true, hint = null)
            when (val result = conversationRepository.createGroup(state.groupTitle, state.selected.map { it.id })) {
                is Outcome.Success -> {
                    closeNewChat()
                    _events.emit(ChatsEvent.OpenConversation(result.value))
                }
                is Outcome.Failure -> _newChat.value = _newChat.value.copy(
                    isCreating = false,
                    hint = result.error.toOnlineOnlyMessage(),
                )
            }
        }
    }

    private fun List<Conversation>.filterByQuery(query: String): List<Conversation> {
        if (query.isBlank()) return this
        val normalized = query.trim().lowercase()
        return filter { conversation ->
            conversation.title.lowercase().contains(normalized) ||
                conversation.lastMessage?.text?.lowercase()?.contains(normalized) == true
        }
    }

    private companion object {
        const val MIN_SEARCH_LENGTH = 2
    }
}
