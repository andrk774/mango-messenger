package com.mango.messenger.ui.conversation

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mango.core.designsystem.component.MessageBubble
import com.mango.core.designsystem.theme.MangoTheme
import com.mango.core.model.MessageDeliveryStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "ru-rRU-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatScreenshotTest {
    @get:Rule val compose = createComposeRule()
    @Test fun day() = snapshot(false, 1f)
    @Test fun nightLargeText() = snapshot(true, 1.4f)

    private fun snapshot(dark: Boolean, scale: Float) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                MangoTheme(darkTheme = dark) {
                    Surface(Modifier.width(360.dp)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MessageBubble("Встречаемся у входа в парк?", false, "14:30",
                                MessageDeliveryStatus.READ, senderName = "Лена")
                            MessageBubble(null, true, "14:31", MessageDeliveryStatus.DELIVERED,
                                mediaContent = { VoicePlayback("sample", load = { null }, durationMs = 48000) })
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Слушать голосовое", useUnmergedTree = true).assertIsDisplayed()
        compose.onRoot().captureRoboImage()
    }
}
