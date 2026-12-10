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
