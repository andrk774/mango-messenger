package com.mango.messenger.ui.conversation

import java.io.File
import java.nio.charset.Charset
import org.junit.Assert.*
import org.junit.Test

class TextAttachmentPreviewTest {
    private fun read(bytes: ByteArray, limit: Int = 1024 * 1024): TextAttachmentPreview {
        val file = File.createTempFile("mango-text-", ".tmp")
        return try { file.writeBytes(bytes); readTextAttachment(file, limit) } finally { file.delete() }
    }

    @Test fun genericMimeStillOpensTxtAndTextParameters() {
        assertTrue(supportsTextPreview("application/octet-stream", "Заметка.TXT"))
        assertTrue(supportsTextPreview("Text/Plain; charset=utf-8", "note"))
        assertFalse(supportsTextPreview("application/octet-stream", "archive.zip"))
    }
    @Test fun decodesRussianAndUnicodeWithoutChangingOriginalBytes() {
        val text = "Заметка: привет!\r\nВторая строка <b>текст</b>"
        assertEquals(text + " 🥭", read((text + " 🥭").toByteArray()).text)
        assertEquals(text, read(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()).text)
        assertEquals(text, read(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)).text)
        assertEquals(text, read(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)).text)
        assertEquals(text, read(text.toByteArray(Charset.forName("windows-1251"))).text)
    }
    @Test fun largeFileShowsBoundedPreviewWithoutBreakingLastCharacter() {
        val result = read("Привет, мир".toByteArray(), 3)
        assertTrue(result.truncated)
        assertEquals("П", result.text)
        assertFalse(read("abc".toByteArray(), 3).truncated)
        assertEquals("", read(byteArrayOf()).text)
    }
    @Test(expected = IllegalArgumentException::class) fun binaryRenamedToTxtDoesNotRenderAsText() {
        read(byteArrayOf(1, 0, 2, 3))
    }
}
