package com.mango.messenger.ui.conversation

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.mango.core.designsystem.component.MessageBubble
import com.mango.core.designsystem.theme.MangoTheme
import com.mango.core.model.Attachment
import com.mango.core.model.AttachmentId
import com.mango.core.model.MessageDeliveryStatus
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue

class AttachmentTapUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fileInsideLongMessageOpensByPhysicalTap() = verifyTap(19)
    @Test fun fileInsideShortMessageOpensByPhysicalTap() = verifyTap(0)

    private fun verifyTap(imageCount: Int) {
        var opened by mutableStateOf(false)
        val attachment = Attachment(AttachmentId("tap-file"), "text/plain", 20, "preview.txt")
        compose.setContent {
            MangoTheme {
                Column(Modifier.fillMaxSize().padding(vertical = 48.dp)) {
                    if (opened) Text("Preview opened")
                    LazyColumn(Modifier.fillMaxSize(), reverseLayout = true) {
                        item {
                            MessageBubble(text = "Twenty attachments", isOutgoing = true,
                                timeLabel = "12:00", deliveryStatus = MessageDeliveryStatus.SENT,
                                modifier = Modifier.combinedClickable(onClick = {}, onLongClick = {}),
                                mediaContent = {
                                    repeat(imageCount) { Spacer(Modifier.height(210.dp)) }
                                    FileAttachment(attachment) { opened = true }
                                })
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("preview.txt").assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertTrue("Attachment callback did not run", opened) }
        compose.onNodeWithText("Preview opened").assertIsDisplayed()
    }
}
