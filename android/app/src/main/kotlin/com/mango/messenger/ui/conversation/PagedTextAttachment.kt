package com.mango.messenger.ui.conversation

import java.io.File
import java.io.Reader
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal const val TEXT_PAGE_CHARS = 48 * 1024
internal data class TextPage(val text: String, val start: Long, val next: Long, val hasMore: Boolean)

private fun textReader(file: File): Reader {
    val probe = file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        var count = 0
        while (count < buffer.size) { val n = input.read(buffer, count, buffer.size - count); if (n < 0) break; count += n }
        buffer.copyOf(count)
    }
    fun starts(vararg value: Int) = probe.size >= value.size && value.indices.all { probe[it].toInt() and 255 == value[it] }
    val (charset, bom) = when {
        starts(255, 254, 0, 0) -> Charset.forName("UTF-32LE") to 4
        starts(0, 0, 254, 255) -> Charset.forName("UTF-32BE") to 4
        starts(239, 187, 191) -> Charsets.UTF_8 to 3
        starts(255, 254) -> Charsets.UTF_16LE to 2
        starts(254, 255) -> Charsets.UTF_16BE to 2
        else -> {
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            val result = decoder.decode(java.nio.ByteBuffer.wrap(probe), java.nio.CharBuffer.allocate(probe.size + 1), probe.size < 64 * 1024)
            (if (result.isError) Charset.forName("windows-1251") else Charsets.UTF_8) to 0
        }
    }
    val input = file.inputStream()
    try {
        repeat(bom) { input.read() }
        return input.reader(charset).buffered(8192)
    } catch (e: Exception) { input.close(); throw e }
}

private fun Reader.skipText(count: Long, checkActive: () -> Unit) {
    var remaining = count
    val buffer = CharArray(8192)
    while (remaining > 0) {
        checkActive()
        val n = read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (n < 0) break
        remaining -= n
    }
}

/** Bounded memory, fixed character offsets; never treats markup as HTML. */
internal fun readTextPage(file: File, start: Long = 0, pageSize: Int = TEXT_PAGE_CHARS, checkActive: () -> Unit = {}): TextPage {
    require(start >= 0 && pageSize in 2..1024 * 1024)
    return textReader(file).use { reader ->
        reader.skipText(start, checkActive)
        val buffer = CharArray(pageSize + 1)
        var count = 0
        while (count < buffer.size) {
            checkActive()
            val n = reader.read(buffer, count, buffer.size - count)
            if (n < 0) break
            count += n
        }
        var shown = minOf(count, pageSize)
        if (count > shown && shown > 0 && buffer[shown - 1].isHighSurrogate()) shown--
        val text = String(buffer, 0, shown)
        require(text.none { it == '\u0000' || (it.code < 32 && it !in "\r\n\t\u000C") }) { "Это бинарный файл или неподдерживаемая кодировка" }
        TextPage(text, start, start + shown, count > shown)
    }
}

/** Search forward on explicit request, including matches crossing read buffers. */
internal fun findTextMatch(file: File, query: String, from: Long, checkActive: () -> Unit = {}): Long? {
    require(query.isNotEmpty() && query.length <= 512 && from >= 0)
    return textReader(file).use { reader ->
        reader.skipText(from, checkActive)
        val buffer = CharArray(8192)
        var tail = ""
        var offset = from
        while (true) {
            checkActive()
            val n = reader.read(buffer)
            if (n < 0) break
            val window = tail + String(buffer, 0, n)
            val found = window.indexOf(query, ignoreCase = true)
            if (found >= 0) return@use offset - tail.length + found
            tail = window.takeLast(query.length - 1)
            offset += n
        }
        null
    }
}
