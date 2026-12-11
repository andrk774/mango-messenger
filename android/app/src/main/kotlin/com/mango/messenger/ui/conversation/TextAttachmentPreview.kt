package com.mango.messenger.ui.conversation

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal fun supportsTextPreview(mimeType: String, fileName: String): Boolean {
    val mime = mimeType.substringBefore(';').trim().lowercase()
    return mime.startsWith("text/") || mime in setOf("application/json", "application/xml", "application/yaml") ||
        fileName.substringAfterLast('.', "").lowercase() in setOf("txt", "md", "csv", "json", "log", "xml", "yaml", "yml")
}

internal data class TextAttachmentPreview(val text: String, val truncated: Boolean)

/** Decode the downloaded/decrypted copy only. The original bytes remain untouched. */
internal fun readTextAttachment(file: File, maxBytes: Int = 1024 * 1024): TextAttachmentPreview {
    require(maxBytes > 0)
    val bytes = file.inputStream().use { input ->
        val buffer = ByteArray(maxBytes + 1)
        var count = 0
        while (count < buffer.size) {
            val read = input.read(buffer, count, buffer.size - count)
            if (read < 0) break
            count += read
        }
        buffer.copyOf(count)
    }
    val truncated = bytes.size > maxBytes
    val length = minOf(bytes.size, maxBytes)
    fun starts(vararg prefix: Int) = length >= prefix.size && prefix.indices.all { bytes[it].toInt() and 255 == prefix[it] }
    val (charset, offset) = when {
        starts(0xFF, 0xFE, 0, 0) -> Charset.forName("UTF-32LE") to 4
        starts(0, 0, 0xFE, 0xFF) -> Charset.forName("UTF-32BE") to 4
        starts(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
        starts(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
        starts(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
        else -> Charsets.UTF_8 to 0
    }
    fun decode(encoding: Charset): String {
        val decoder = encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes, offset, length - offset)
        val output = java.nio.CharBuffer.allocate(length + 1)
        // A bounded preview can end halfway through a code point. Leave that suffix unread.
        val result = decoder.decode(input, output, !truncated)
        if (result.isError) result.throwException()
        output.flip()
        return output.toString()
    }
    val text = try { decode(charset) } catch (e: CharacterCodingException) {
        if (offset != 0 || charset != Charsets.UTF_8) throw e
        decode(Charset.forName("windows-1251"))
    }
    require(text.none { it == '\u0000' || (it.code < 32 && it !in "\r\n\t\u000C") }) { "Unsupported text encoding or binary file" }
    return TextAttachmentPreview(text, truncated)
}
