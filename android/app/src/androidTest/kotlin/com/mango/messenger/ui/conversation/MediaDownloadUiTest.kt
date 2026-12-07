package com.mango.messenger.ui.conversation

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.mango.core.designsystem.theme.MangoTheme
import com.mango.core.model.Attachment
import com.mango.core.model.AttachmentId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MediaDownloadUiTest {
    @get:Rule val compose=createComposeRule()
    private val photo=Attachment(AttachmentId("00000000-0000-0000-0000-000000000001"),"image/jpeg",100,"photo.jpg")
    @Test fun blockedAutoDownloadMakesNoRequestButManualTapWorks() {
        var requests=0
        compose.setContent { MangoTheme { Surface {
            ImageAttachment(photo,{requests++;null},false,{})
        } } }
        compose.onNodeWithText("Нажмите, чтобы загрузить фото").assertIsDisplayed()
        compose.runOnIdle {assertEquals(0,requests)}
        compose.onNodeWithText("Нажмите, чтобы загрузить фото").performClick()
        compose.onNodeWithText("Не удалось загрузить. Нажмите ещё раз").assertIsDisplayed()
        compose.runOnIdle {assertEquals(1,requests)}
    }
    @Test fun enablingAutoDownloadLoadsVisiblePhoto() {
        val allowed=mutableStateOf(false)
        var requests=0
        compose.setContent { MangoTheme { Surface {
            ImageAttachment(photo,{requests++;null},allowed.value,{})
        } } }
        compose.runOnIdle {assertEquals(0,requests);allowed.value=true}
        compose.waitForIdle()
        compose.runOnIdle {assertEquals(1,requests);allowed.value=false}
        compose.waitForIdle()
        compose.runOnIdle {assertEquals(1,requests)}
    }
    @Test fun aiTaskActionCanBeReachedWithoutExpandingSheet() {
        var tasks=0
        compose.setContent { MangoTheme { ChatToolsSheet(true,true,true,{},{},{},{tasks++},{}) } }
        compose.onNodeWithText("Создать задачу").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {assertEquals(1,tasks)}
    }
}
