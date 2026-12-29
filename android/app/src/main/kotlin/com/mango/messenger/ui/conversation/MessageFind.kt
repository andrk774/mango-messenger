package com.mango.messenger.ui.conversation

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class FindKind(val label: String) {
    ALL("Все"), MEDIA("Фото и видео"), AUDIO("Аудио"), FILES("Файлы"), LINKS("Ссылки"), TEXT("Текст"),
}

internal data class FindSpec(
    val query: String = "",
    val author: String = "",
    val kind: FindKind = FindKind.ALL,
    val day: LocalDate? = null,
) {
    val hasFilter get() = day != null || author.isNotEmpty() || kind != FindKind.ALL
    val useTextIndex get() = query.length >= 2 && kind in listOf(FindKind.ALL, FindKind.TEXT, FindKind.LINKS)

    fun matches(row: FoundMessage, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (day != null && row.time.atZone(zone).toLocalDate() != day) return false
        if (!row.sender.contains(author, ignoreCase = true)) return false
        val textMatch = row.text.contains(query, ignoreCase = true)
        return when (kind) {
            FindKind.ALL -> textMatch
            FindKind.TEXT -> row.text.isNotEmpty() && row.files.isEmpty() && textMatch
            FindKind.LINKS -> textMatch && link.containsMatchIn(row.text)
            else -> (row.voice && kind == FindKind.AUDIO && textMatch) || row.files.any {
                it.kind == kind && (textMatch || it.name.contains(query, ignoreCase = true))
            }
        }
    }

    private companion object {
        val link = Regex("""https?://[^\s<>]+""", RegexOption.IGNORE_CASE)
    }
}

internal data class FoundFile(val name: String, val mime: String) {
    val kind get() = when (mime.substringBefore('/').lowercase()) {
        "audio" -> FindKind.AUDIO
        "video", "image" -> FindKind.MEDIA
        else -> FindKind.FILES
    }
    val visibleName get() = name.filterNot {
        it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
    }.ifBlank { "Вложение" }
}

internal data class FoundMessage(
    val id: String,
    val sender: String,
    val text: String,
    val time: Instant,
    val voice: Boolean,
    val files: List<FoundFile>,
)

internal data class FindPage(
    val items: List<FoundMessage> = emptyList(),
    val next: Long? = null,
    val local: Boolean = false,
    val checked: Int = 0,
)

internal fun ConversationUiState.findLoaded(spec: FindSpec): FindPage {
    val rows = messages.asSequence().filter {
        it.conversationId.value == conversationId && it.deletedAt == null
    }.map { m ->
        val sender = memberNames[m.senderId] ?: when {
            m.senderId == currentUserId -> "Вы"
            !isGroup -> title
            else -> "Участник"
        }
        FoundMessage(m.id.value, sender, m.text.orEmpty(), m.createdAt, m.type.name == "VOICE",
            m.attachments.map { FoundFile(it.fileName, it.mimeType) })
    }.filter { spec.matches(it) }.distinctBy { it.id }.toList()
    return FindPage(rows, local = true, checked = messages.size)
}
