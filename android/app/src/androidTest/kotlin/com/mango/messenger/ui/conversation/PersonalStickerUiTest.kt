package com.mango.messenger.ui.conversation

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.mango.core.designsystem.theme.MangoTheme
import com.mango.core.network.PersonalStickerDto
import com.mango.core.network.PersonalStickerImageDto
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PersonalStickerUiTest {
    @get:Rule val compose=createComposeRule()
    private val pixel="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jE1sAAAAASUVORK5CYII="
    @Test fun selectionNeedsExplicitSendAndUnavailableAiIsHidden(){
        var sends=0
        compose.setContent { MangoTheme { PersonalStickerPicker(
            load={listOf(PersonalStickerDto("test","Лисёнок","image/png",68,"2026-12-08"))},
            image={_,_->PersonalStickerImageDto(pixel,"image/png")},save={_,_,_->},delete={},
            onSend={sends++;true},onDismiss={},onCreate=null
        ) } }
        compose.onNodeWithText("Создать стикер с ИИ").assertDoesNotExist()
        compose.onNodeWithText("Лисёнок").assertIsDisplayed()
        val instrumentation=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            java.io.File(instrumentation.targetContext.cacheDir,"personal-stickers-ui.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
            bitmap.recycle()
        }
        compose.onNodeWithText("Лисёнок").performScrollTo().performClick()
        compose.waitUntil(5000){compose.onAllNodesWithText("Отправить").fetchSemanticsNodes().isNotEmpty()}
        compose.runOnIdle{assertEquals(0,sends)}
        compose.onNodeWithText("Отправить",substring=false).performClick()
        compose.waitForIdle();compose.runOnIdle{assertEquals(1,sends)}
    }
    @Test fun unavailableStudioDoesNotShowPromptOrGenerateButton(){
        compose.setContent { MangoTheme { ImageStudio(generate={_,_->error("must not generate")},save={_,_,_->},available={false},onClose={}) } }
        compose.waitForIdle()
        compose.onNodeWithText("Описание изображения").assertDoesNotExist()
        compose.onNodeWithText("Сгенерировать").assertDoesNotExist()
    }
}
