package com.mango.messenger.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mango.core.datastore.*
import com.mango.core.designsystem.component.MessageBubble
import com.mango.core.designsystem.component.SectionHeader
import com.mango.core.model.MessageDeliveryStatus
import com.mango.messenger.ui.conversation.ConversationBackdrop
import com.mango.messenger.ui.conversation.chatMessageColors
import kotlin.math.roundToInt

@Composable
internal fun AppearanceSettings(settings: UserSettings, vm: SettingsViewModel) {
    SectionHeader("Тема приложения")
    ThemeModeSelector(settings.themeMode, vm::setThemeMode)
    Surface(Modifier.fillMaxWidth().padding(16.dp), shape=RoundedCornerShape(24.dp)) {
        val colors=chatMessageColors(settings.messageColor)
        Box {
            ConversationBackdrop(chatBackgroundColor(settings.chatBackground),Modifier.matchParentSize())
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("Предпросмотр чата",style=MaterialTheme.typography.labelMedium,color=colors.ink)
                MessageBubble("Планы на выходные?",false,"12:40",MessageDeliveryStatus.DELIVERED,
                    backgroundColor=colors.incoming,foregroundColor=colors.ink,textSize=settings.messageTextSize)
                MessageBubble("Давай выберемся на прогулку ☀️",true,"12:41",MessageDeliveryStatus.READ,
                    backgroundColor=colors.outgoing,foregroundColor=colors.ink,textSize=settings.messageTextSize)
            }
        }
    }
    SettingsGroup {
        var size by remember(settings.messageTextSize) {mutableFloatStateOf(settings.messageTextSize.toFloat())}
        Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=16.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Размер текста сообщений")
            Text("${size.roundToInt()}",color=MaterialTheme.colorScheme.primary)
        }
        Slider(value=size,onValueChange={size=it;vm.setMessageTextSize(it.roundToInt())},valueRange=14f..22f,steps=7,
            modifier=Modifier.padding(horizontal=16.dp).semantics{contentDescription="Размер текста сообщений"})
    }
    SectionHeader("Фон чата")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        ChatBackground.entries.forEach { value ->
            val label=when(value){ChatBackground.DEFAULT->"Mango";ChatBackground.BLUE->"Небо";ChatBackground.MINT->"Мята";ChatBackground.LILAC->"Сирень";ChatBackground.SAND->"Песок"}
            FilterChip(selected=settings.chatBackground==value,onClick={vm.setChatBackground(value)},label={Text(label)},
                leadingIcon={Surface(color=chatBackgroundColor(value),shape=RoundedCornerShape(6.dp)){Box(Modifier.size(20.dp))}})
        }
    }
    SectionHeader("Цвет ваших сообщений")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        MessageColor.entries.forEach { value ->
            val label=when(value){MessageColor.BLUE->"Голубой";MessageColor.MINT->"Мятный";MessageColor.LILAC->"Сиреневый";MessageColor.SAND->"Песочный"}
            FilterChip(selected=settings.messageColor==value,onClick={vm.setMessageColor(value)},label={Text(label)},
                leadingIcon={Surface(color=chatMessageColors(value).outgoing,shape=RoundedCornerShape(6.dp)){Box(Modifier.size(20.dp))}})
        }
    }
    SettingsGroup {
        SwitchRow("Динамические цвета",settings.dynamicColorEnabled,vm::setDynamicColor,"Цвета интерфейса из обоев Android в светлой теме")
    }
    Text("Изменения применяются сразу и сохраняются на этом устройстве.",Modifier.padding(20.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
