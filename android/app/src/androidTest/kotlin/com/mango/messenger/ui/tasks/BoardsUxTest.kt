package com.mango.messenger.ui.tasks

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.mango.core.designsystem.theme.MangoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class BoardsUxTest {
    @get:Rule val compose = createComposeRule()
    private val card = BoardCard("t1", "Обновить приложение", "todo", 0, listOf("Релиз"), "2026-12-12", "Анна", 2)
    private val detail = BoardDetail(BoardSummary("b1", "Команда Mango", "u1", "c1"), 1,
        listOf(BoardColumn("todo", "Нужно сделать"), BoardColumn("work", "В работе"), BoardColumn("done", "Готово")), listOf(card))
    private fun screenshot(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.waitForIdle()
        checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()).let { image -> File(context.getExternalFilesDir(null), "$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; image.recycle() }
    }
    @Test fun columnsSearchAndMoveAreReachable() {
        var moved: BoardCard? = null
        compose.setContent { MangoTheme { Surface(Modifier.fillMaxSize()) { BoardColumns(detail, false, {}, {}, { moved = it }) } } }
        compose.onNodeWithText("Обновить приложение").assertIsDisplayed()
        screenshot("boards-columns")
        compose.onNodeWithText("В работе · 0").performClick()
        compose.onNodeWithContentDescription("Добавить карточку: В работе").assertIsDisplayed()
        compose.onNodeWithText("Карточки, теги и исполнители").performTextInput("Анна")
        compose.onNodeWithText("Обновить приложение").assertIsDisplayed()
        compose.onNodeWithText("Найдено: 1 · во всех колонках").assertIsDisplayed()
        compose.onNodeWithText("Перенести").performClick()
        assertEquals("t1", moved?.id)
        screenshot("boards-search")
    }
    @Test fun moveDialogRetainsChoiceAndShowsConflict() {
        var result: Pair<String, Int>? = null
        var refreshes = 0
        var conflict by mutableStateOf<String?>("Доска изменена другим участником")
        compose.setContent { MangoTheme(darkTheme = true) {
            MoveBoardCardDialog(card, detail, false, conflict, {}, { refreshes++; conflict = null }, { col, pos -> result = col to pos })
        } }
        compose.onNodeWithText("В работе").performClick()
        compose.onNodeWithText("Доска изменена другим участником").assertIsDisplayed()
        screenshot("boards-move-dark")
        compose.onNodeWithText("Обновить доску").performClick()
        assertEquals(1, refreshes)
        compose.onNodeWithText("Доска изменена другим участником").assertDoesNotExist()
        compose.onNodeWithText("Перенести", substring = false).performClick()
        assertEquals("work" to 0, result)
    }
    @Test fun directoryFiltersPersonalAndTeamBoards() {
        var selected: String? = null
        compose.setContent { MangoTheme { Surface { BoardDirectory(listOf(detail.summary, BoardSummary("b2", "Личные планы", "u1", null)), false) { selected = it } } } }
        compose.onNodeWithText("Личные", substring = false).performClick()
        compose.onNodeWithText("Команда Mango").assertDoesNotExist()
        compose.onNodeWithText("Личные планы").performClick()
        assertEquals("b2", selected)
        screenshot("boards-directory")
    }
}
