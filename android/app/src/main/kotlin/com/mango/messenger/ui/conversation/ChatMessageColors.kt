package com.mango.messenger.ui.conversation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.staticCompositionLocalOf
import com.mango.core.datastore.MessageColor
import com.mango.core.datastore.UserSettings

internal val LocalChatAppearance = staticCompositionLocalOf { UserSettings() }

internal data class ChatMessageColors(val incoming: Color, val outgoing: Color, val ink: Color, val muted: Color, val accent: Color)

@Composable internal fun chatMessageColors(selected: MessageColor = LocalChatAppearance.current.messageColor): ChatMessageColors {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .3f
    val outgoing = when(selected) {
        MessageColor.BLUE -> if(dark) Color(0xFF354F6B) else Color(0xFFDEEFFC)
        MessageColor.MINT -> if(dark) Color(0xFF284B41) else Color(0xFFD9F2E5)
        MessageColor.LILAC -> if(dark) Color(0xFF493C60) else Color(0xFFEBE1FA)
        MessageColor.SAND -> if(dark) Color(0xFF51462F) else Color(0xFFF6EBCF)
    }
    return if(dark) ChatMessageColors(Color(0xFF29333E),outgoing,Color(0xFFF4F8FC),Color(0xFFC1D2E3),Color(0xFFAFD6FF))
        else ChatMessageColors(Color.White,outgoing,Color(0xFF18324A),Color(0xFF526E87),Color(0xFF246FBA))
}
