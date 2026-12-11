package com.mango.messenger.ui.conversation

import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.mango.core.designsystem.theme.MangoTheme
import com.mango.core.model.Attachment
import com.mango.core.model.AttachmentId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class AttachmentViewerUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun largeTxtShowsBeginningAndKeepsCloseButtonResponsive() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val firstLine="Начало большого TXT-файла"
        val file=File.createTempFile("large-preview-", ".txt",context.cacheDir).apply {
            writeText(firstLine+"\n"+"Проверочная строка без личных данных.\n".repeat(18000))
        }
        val item=Attachment(AttachmentId("large-txt"),"text/plain",file.length(),"large.txt")
        var open by mutableStateOf(true)
        try {
            compose.setContent { MangoTheme { if(open) AttachmentViewer(item,emptyList(),"",load={file},select={},openExternal={},close={open=false}) } }
            compose.waitUntil(10000) { compose.onAllNodesWithText(firstLine,substring=true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(firstLine,substring=true).assertIsDisplayed()
            compose.onNodeWithText("Показано начало файла (до 1 МБ). Сохраните оригинал, чтобы прочитать полностью.").assertIsDisplayed()
            compose.onNodeWithText("Закрыть").performClick()
            compose.onNodeWithText("large.txt").assertDoesNotExist()
        } finally { file.delete() }
    }
    @Test fun txtWithGenericMimeShowsRussianUtf16Contents() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val expected="Текст внутри TXT: первая строка\nВторая строка"
        val file=File.createTempFile("preview-", ".bin",context.cacheDir).apply {
            writeBytes(byteArrayOf(0xFF.toByte(),0xFE.toByte())+expected.toByteArray(Charsets.UTF_16LE))
        }
        val item=Attachment(AttachmentId("generic-txt"),"application/octet-stream",file.length(),"Заметка.TXT")
        try {
            compose.setContent { MangoTheme { AttachmentViewer(item,emptyList(),"",load={file},select={},openExternal={},close={}) } }
            compose.waitUntil(5000) { compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(expected).assertIsDisplayed()
            compose.onNodeWithText("Сохранить").assertIsEnabled()
            compose.onNodeWithText("Предпросмотр этого формата недоступен").assertDoesNotExist()
        } finally { file.delete() }
    }
    @Test fun failedDecryptionCanBeRetriedAndTextIsShown() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File.createTempFile("preview-", ".txt",context.cacheDir).apply { writeText("Содержимое тестового документа") }
        val item=Attachment(AttachmentId("preview"),"text/plain",file.length(),"example.txt")
        var attempts=0
        var open by mutableStateOf(true)
        try {
            compose.setContent { MangoTheme { if(open) AttachmentViewer(item,listOf(item),"Подпись к файлу",
                load={attempts++;if(attempts==1)throw java.io.IOException("Synthetic decryption failure");file},
                select={},openExternal={},close={open=false}) } }
            compose.onNodeWithText("Не удалось загрузить или расшифровать вложение.").assertIsDisplayed()
            compose.onNodeWithText("Повторить").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText("Содержимое тестового документа").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Сохранить").assertIsEnabled()
            compose.onNodeWithText("Подпись к файлу").assertIsDisplayed()
            compose.onNodeWithText("Закрыть").performClick()
            compose.runOnIdle { assertEquals(2,attempts) }
            compose.onNodeWithText("example.txt").assertDoesNotExist()
        } finally { file.delete() }
    }
    @Test fun twentyDraftsSupportIndividualRemovalAndLockDuringSend() {
        var files by mutableStateOf((1..20).map { SelectedAttachment(Uri.parse("content://qa/file/$it"),"file-$it.txt","text/plain") })
        var busy by mutableStateOf(true)
        compose.setContent { MangoTheme { DraftAttachmentStrip(files,busy) { uri-> files=files.filterNot {it.uri==uri} } } }
        compose.onNodeWithText("Вложения · 20 / 20").assertIsDisplayed()
        compose.onNodeWithContentDescription("Удалить вложение file-1.txt").assertIsNotEnabled()
        compose.runOnIdle { busy=false }
        compose.onNodeWithContentDescription("Удалить вложение file-1.txt").performClick()
        compose.onNodeWithText("Вложения · 19 / 20").assertIsDisplayed()
        compose.runOnIdle { assertEquals(19,files.size);assertEquals("file-2.txt",files.first().name) }
    }
}
