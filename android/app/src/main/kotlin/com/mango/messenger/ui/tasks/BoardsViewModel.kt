package com.mango.messenger.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mango.core.network.auth.SessionManager
import com.mango.core.network.di.AuthenticatedClient
import com.mango.core.network.di.ServerConfig
import com.mango.core.sync.EventApplier
import com.mango.core.common.Outcome
import com.mango.core.network.TasksRemoteDataSource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject

data class BoardColumn(val id: String, val title: String)
data class BoardSummary(val id: String, val title: String, val owner: String, val chat: String?)
data class BoardCard(val id: String, val title: String, val column: String, val position: Int,
    val tags: List<String>, val due: String, val assignees: String, val comments: Int)
data class BoardDetail(val summary: BoardSummary, val version: Long, val columns: List<BoardColumn>, val cards: List<BoardCard>)
data class BoardsState(val boards: List<BoardSummary> = emptyList(), val detail: BoardDetail? = null,
    val chats: List<Pair<String, String>> = emptyList(), val user: String? = null,
    val busy: Boolean = false, val error: String? = null)

internal fun validBoardColumns(columns: List<BoardColumn>): Boolean = columns.size in 1..20 &&
    columns.map { it.id }.distinct().size == columns.size && columns.all {
        it.id.matches(Regex("[A-Za-z0-9_-]{1,64}")) && it.title.trim().length in 1..80
    }

@HiltViewModel
class BoardsViewModel @Inject constructor(
    @AuthenticatedClient client: OkHttpClient, private val config: ServerConfig,
    private val session: SessionManager, private val applier: EventApplier, private val tasks: TasksRemoteDataSource,
) : ViewModel() {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    val state = MutableStateFlow(BoardsState())
    private suspend fun api(path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(config.baseUrl.trimEnd('/') + "/v1" + path)
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        client.newCall(request.build()).execute().use {
            check(it.isSuccessful) { when (it.code) {
                409 -> "Доска изменена другим участником. Обновите её и повторите действие."
                403 -> "Нет доступа к доске или этому действию."
                401 -> "Войдите в аккаунт снова."
                else -> "Сервер отклонил действие (${it.code}). Проверьте данные и обновите доску."
            } }
            JSONObject(it.body.string())
        }
    }
    private fun run(action: suspend () -> Unit) {
        if (state.value.busy) return
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state.value = state.value.copy(error = if (e is IllegalStateException) e.message else "Нет соединения. Доски требуют доступа к серверу; повторите после подключения.") }
            finally { state.value = state.value.copy(busy = false) }
        }
    }
    private fun JSONObject.summary() = BoardSummary(getString("id"), getString("title"), getString("ownerId"), optString("conversationId").takeIf { it.isNotBlank() && it != "null" })
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private suspend fun loadList() {
        val boards = api("/boards").getJSONArray("items").objects().map { it.summary() }
        val chats = api("/conversations").getJSONArray("items").objects().map { it.getString("id") to it.optString("title", "Чат") }
        state.value = state.value.copy(boards = boards, chats = chats, user = session.currentUserId())
    }
    private suspend fun loadBoard(id: String) {
        val b = api("/boards/$id")
        val tasks = b.getJSONArray("tasks").objects().associateBy { it.getString("id") }
        val cards = b.getJSONArray("cards").objects().mapNotNull { c ->
            val t = tasks[c.getString("taskId")] ?: return@mapNotNull null
            val tags = c.getJSONArray("tags")
            BoardCard(t.getString("id"), t.getString("title"), c.getString("columnId"), c.getInt("position"),
                (0 until tags.length()).map { tags.getString(it) }, t.optString("dueAt").takeUnless { it == "null" }.orEmpty(),
                t.optJSONArray("assignees")?.objects()?.joinToString { it.optString("displayName") }.orEmpty(), t.optInt("commentCount"))
        }
        state.value = state.value.copy(detail = BoardDetail(b.summary(), b.getLong("version"),
            b.getJSONArray("columns").objects().map { BoardColumn(it.getString("id"), it.getString("title")) }, cards))
    }
    fun refresh() = run { loadList(); state.value.detail?.let { loadBoard(it.summary.id) } }
    fun open(id: String) = run { loadBoard(id) }
    fun back() { if (!state.value.busy) state.value = state.value.copy(detail = null, error = null) }
    fun create(title: String, chat: String?, id: String, done: () -> Unit) = run {
        require(title.trim().length in 1..120)
        val b = api("/boards", JSONObject().put("id", id).put("title", title.trim()).apply { if (chat != null) put("conversationId", chat) })
        loadList(); loadBoard(b.getString("id")); done()
    }
    private suspend fun change(body: JSONObject) {
        val b = checkNotNull(state.value.detail)
        api("/boards/${b.summary.id}", body.put("version", b.version))
        loadBoard(b.summary.id)
    }
    fun settings(title: String, columns: List<BoardColumn>, done: () -> Unit = {}) = run {
        require(validBoardColumns(columns) && title.trim().length in 1..120)
        change(JSONObject().put("op", "settings").put("title", title.trim()).put("columns", JSONArray(columns.map { JSONObject().put("id", it.id).put("title", it.title.trim()) })))
        loadList(); done()
    }
    fun delete(done: () -> Unit = {}) = run {
        val b = checkNotNull(state.value.detail)
        api("/boards/${b.summary.id}", JSONObject().put("op", "delete").put("version", b.version))
        state.value = state.value.copy(detail = null); done(); loadList()
    }
    fun move(card: BoardCard, column: String, position: Int, done: () -> Unit = {}) = run {
        change(JSONObject().put("op", "place").put("taskId", card.id).put("columnId", column)
            .put("position", position).put("tags", JSONArray(card.tags)))
        done()
    }
    // Retain task ID after a network failure so a retry never creates a second task.
    private val draftIds = mutableMapOf<List<String>, String>()
    fun createCard(title: String, description: String, column: String, done: () -> Unit = {}) = run {
        val b = checkNotNull(state.value.detail)
        val draftKey = listOf(b.summary.id, column, title.trim(), description)
        val id = draftIds.getOrPut(draftKey) { UUID.randomUUID().toString() }
        api("/tasks", JSONObject().put("taskId", id).put("title", title.trim()).put("description", description)
            .put("priority", "MEDIUM").put("assigneeIds", JSONArray()).apply { b.summary.chat?.let { put("conversationId", it) } })
        change(JSONObject().put("op", "place").put("taskId", id).put("columnId", column).put("tags", JSONArray()))
        draftIds.remove(draftKey)
        done()
    }
    fun openTask(id: String, navigate: (String) -> Unit) = run {
        when (val result = tasks.task(id)) {
            is Outcome.Success -> { applier.applyServerTask(result.value); navigate(id) }
            is Outcome.Failure -> error("Не удалось открыть задачу. Обновите доску и проверьте соединение.")
        }
    }
}
