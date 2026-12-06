package com.mango.messenger.ui.tasks

import android.app.Application
import com.mango.core.network.auth.SessionManager
import com.mango.core.network.di.ServerConfig
import com.mango.core.sync.EventApplier
import com.mango.core.network.TasksRemoteDataSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import com.mango.core.common.Outcome
import com.mango.core.network.dto.TaskDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class BoardsViewModelTest {
    @Before fun setup() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun teardown() { Dispatchers.resetMain() }
    private val fixture = """{"id":"b1","ownerId":"u1","title":"Team","conversationId":"c1","version":7,
        "columns":[{"id":"todo","title":"New"},{"id":"done","title":"Done"}],
        "cards":[{"taskId":"t1","columnId":"todo","position":0,"tags":["urgent"]}],
        "tasks":[{"id":"t1","title":"Card","dueAt":null,"commentCount":2,"assignees":[{"displayName":"Anna"}]}]}"""
    private fun model(applier: EventApplier = mockk(), tasks: TasksRemoteDataSource = mockk(), handler: (String, String?) -> Pair<Int, String>): BoardsViewModel {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = request.body?.let { val buffer = Buffer(); it.writeTo(buffer); buffer.readUtf8() }
            val result = handler(request.url.encodedPath, body)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(result.first).message("test").body(result.second.toResponseBody()).build()
        }.build()
        val session = mockk<SessionManager>(); coEvery { session.currentUserId() } returns "u1"
        return BoardsViewModel(client, ServerConfig("https://mango.example/"), session, applier, tasks)
    }
    private fun awaitIdle(m: BoardsViewModel) = runBlocking { withTimeout(5000) { while (m.state.value.busy) delay(10) } }

    @Test fun movePreservesTagsAndUsesBoardVersion() {
        var sent: JSONObject? = null
        val m = model { _, body -> if (body != null) sent = JSONObject(body); 200 to fixture }
        m.open("b1"); awaitIdle(m)
        val card = m.state.value.detail!!.cards.single()
        assertEquals("Anna", card.assignees); assertEquals("", card.due); assertEquals(2, card.comments)
        m.move(card, "done", 2); awaitIdle(m)
        val request = checkNotNull(sent)
        assertEquals(7, request.getInt("version")); assertEquals("done", request.getString("columnId"))
        assertEquals(2, request.getInt("position")); assertEquals("urgent", request.getJSONArray("tags").getString(0))
    }
    @Test fun conflictKeepsVisibleBoardAndDoesNotRetryMutation() {
        var mutations = 0
        val m = model { _, body -> if (body == null) 200 to fixture else { mutations++; 409 to "{}" } }
        m.open("b1"); awaitIdle(m)
        var closed = false
        m.move(m.state.value.detail!!.cards.single(), "done", 0) { closed = true }; awaitIdle(m)
        assertFalse("The move dialog must remain open on a server conflict", closed)
        assertEquals(1, mutations); assertEquals("todo", m.state.value.detail!!.cards.single().column)
        assertTrue(m.state.value.error!!.contains("Обновите"))
    }
    @Test fun successfulMoveClosesDialogOnlyAfterRefreshedBoard() {
        var moved = false
        val m = model { _, body -> if (body != null) moved = true; 200 to fixture }
        m.open("b1"); awaitIdle(m)
        var closed = false
        m.move(m.state.value.detail!!.cards.single(), "done", 0) { assertTrue(moved); closed = true }; awaitIdle(m)
        assertTrue(closed)
    }
    @Test fun searchFindsCardsAcrossTitlesTagsAndAssignees() {
        val c = BoardCard("t1", "Обновить приложение", "todo", 0, listOf("Релиз"), "", "Анна", 0)
        assertTrue(boardCardMatches(c, "  приложение  "))
        assertTrue(boardCardMatches(c, "РЕЛИЗ"))
        assertTrue(boardCardMatches(c, "анна"))
        assertFalse(boardCardMatches(c, "Дизайн"))
    }
    @Test fun cardRetryReusesTaskIdAfterPlacementFailure() {
        val ids = mutableListOf<String>()
        var placements = 0
        val m = model { path, body ->
            when {
                path == "/v1/tasks" -> { ids += JSONObject(body!!).getString("taskId"); 200 to "{}" }
                body != null -> { placements++; (if (placements == 1) 409 else 200) to fixture }
                else -> 200 to fixture
            }
        }
        m.open("b1"); awaitIdle(m)
        m.createCard("Test", "Description", "todo"); awaitIdle(m)
        assertNotNull(m.state.value.error)
        m.createCard("Test", "Description", "todo"); awaitIdle(m)
        assertEquals(2, ids.size); assertEquals(ids[0], ids[1]); assertNull(m.state.value.error)
    }
    @Test fun columnsRejectDuplicatesAndEmptyTitles() {
        assertTrue(validBoardColumns(listOf(BoardColumn("todo", "New"))))
        assertFalse(validBoardColumns(emptyList()))
        assertFalse(validBoardColumns(listOf(BoardColumn("todo", "  "))))
        assertFalse(validBoardColumns(listOf(BoardColumn("todo", "New"), BoardColumn("todo", "Other"))))
    }
    @Test fun opensExactTaskWithoutRelyingOnFirstPageOfTasks() {
        val tasks = mockk<TasksRemoteDataSource>()
        val applier = mockk<EventApplier>()
        val dto = mockk<TaskDto>()
        coEvery { tasks.task("old-task") } returns Outcome.Success(dto)
        coEvery { applier.applyServerTask(dto) } returns Unit
        val m = model(applier, tasks) { _, _ -> error("No board request expected") }
        var opened: String? = null
        m.openTask("old-task") { opened = it }; awaitIdle(m)
        assertEquals("old-task", opened)
        coVerify(exactly = 1) { tasks.task("old-task") }
        coVerify(exactly = 1) { applier.applyServerTask(dto) }
    }
}
