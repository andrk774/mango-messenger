package com.mango.core.data.repository

import com.mango.core.common.AppError
import com.mango.core.common.DispatcherProvider
import com.mango.core.common.Outcome
import com.mango.core.data.session.AccountGuard
import com.mango.core.database.MangoDatabase
import com.mango.core.database.entity.ChatFolderCache
import com.mango.core.model.ConversationId
import com.mango.core.network.MessagingRemoteDataSource
import com.mango.core.network.dto.ChatFolderDto
import com.mango.core.network.dto.SaveFolderDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Membership preferences are private. Never write a response into another account's cache. */
@Singleton
class ChatOrganizationRepository @Inject constructor(
    database: MangoDatabase,
    private val remote: MessagingRemoteDataSource,
    private val accounts: AccountGuard,
    private val dispatchers: DispatcherProvider,
) {
    private val dao = database.conversationDao()
    private val folderLock = Mutex()

    fun folders(): Flow<List<ChatFolderDto>> = dao.observeFolderCache().map(::decodeFolders).flowOn(dispatchers.io)

    private fun decodeFolders(payload: String?): List<ChatFolderDto> = if (payload == null) emptyList()
        else runCatching { Json.decodeFromString<List<ChatFolderDto>>(payload) }.getOrDefault(emptyList())

    private suspend fun withOwner(change: suspend (String) -> Outcome<Unit>): Outcome<Unit> =
        withContext(dispatchers.io) {
            try {
                accounts.withVerifiedOwner(change) ?: Outcome.Failure(AppError.Unauthorized)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Outcome.Failure(AppError.Storage(e))
            }
        }

    suspend fun organize(id: ConversationId, pinned: Boolean? = null, archived: Boolean? = null) =
        withOwner {
            when (val response = remote.setOrganization(id.value, pinned, archived)) {
                is Outcome.Failure -> response
                is Outcome.Success -> {
                    // Do not overwrite drafts, receipts or an incoming message with a stale chat snapshot.
                    val chat = response.value
                    if (chat.id != id.value || (pinned != null && chat.isPinned != pinned) ||
                        (archived != null && chat.isArchived != archived) || (chat.isArchived && chat.isPinned)
                    ) return@withOwner Outcome.Failure(AppError.Server())
                    dao.setOrganization(id.value, chat.isPinned, chat.isArchived)
                    Outcome.Success(Unit)
                }
            }
        }

    suspend fun refreshFolders(): Outcome<Unit> = withOwner { owner ->
        folderLock.withLock {
            when (val response = remote.chatFolders()) {
                is Outcome.Failure -> response
                is Outcome.Success -> {
                    dao.saveFolderCache(ChatFolderCache(owner, Json.encodeToString(response.value.items)))
                    Outcome.Success(Unit)
                }
            }
        }
    }

    suspend fun saveFolder(folder: ChatFolderDto, delete: Boolean = false): Outcome<Unit> =
        withOwner { owner ->
            folderLock.withLock {
                val current = decodeFolders(dao.folderCache(owner))
                val next = current.toMutableList()
                val index = current.indexOfFirst { it.id == folder.id }
                if (delete) {
                    val result = remote.deleteFolder(folder.id, folder.version)
                    if (result is Outcome.Failure) return@withLock result
                    if (index >= 0) next.removeAt(index)
                } else {
                    val body = SaveFolderDto(folder.title, folder.rule, folder.version, folder.include, folder.exclude)
                    val saved = when (val result = remote.saveFolder(folder.id, body)) {
                        is Outcome.Failure -> return@withLock result
                        is Outcome.Success -> folder.copy(version = result.value.version)
                    }
                    if (index < 0) next.add(saved) else next[index] = saved
                }
                dao.saveFolderCache(ChatFolderCache(owner, Json.encodeToString(next)))
                Outcome.Success(Unit)
            }
        }
}
