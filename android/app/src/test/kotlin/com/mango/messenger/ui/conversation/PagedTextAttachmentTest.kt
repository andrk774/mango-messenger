package com.mango.messenger.ui.conversation

import java.io.File
import java.nio.charset.Charset
import org.junit.Assert.*
import org.junit.Test

class PagedTextAttachmentTest {
    private fun withFile(bytes: ByteArray, test: (File) -> Unit) {
        val file = File.createTempFile("mango-pages-", ".txt")
        try { file.writeBytes(bytes); test(file) } finally { file.delete() }
    }
    @Test fun pagesReassembleEmojiAndCyrillicWithoutDroppingCharacters() {
        val original = "Привет 🥭\n".repeat(15000)
        withFile(original.toByteArray()) { file ->
            var offset = 0L; val result = StringBuilder()
            do { val page = readTextPage(file, offset, 257); assertTrue(page.text.length <= 257); result.append(page.text); offset = page.next } while (page.hasMore)
            assertEquals(original, result.toString())
        }
    }
    @Test fun utf16AndLegacyCyrillicSupportPagingAndSearch() {
        val text = "Первая строка\nНужное слово\nПоследняя"
        val variants = listOf(text.toByteArray(Charset.forName("windows-1251")), byteArrayOf(-1, -2) + text.toByteArray(Charsets.UTF_16LE), byteArrayOf(-2, -1) + text.toByteArray(Charsets.UTF_16BE))
        variants.forEach { bytes -> withFile(bytes) { file -> assertEquals(text, readTextPage(file).text); assertEquals(text.indexOf("Нужное").toLong(), findTextMatch(file, "нужное", 0)) } }
    }
    @Test fun fullFileSearchFindsMatchBeyondInitialPreviewAndAcrossBufferBoundary() {
        val text = "a".repeat(1024 * 1024 + 8190) + "needle" + "b".repeat(50)
        withFile(text.toByteArray()) { file ->
            assertTrue(readTextPage(file).hasMore)
            val found = findTextMatch(file, "needle", 0)!!
            assertEquals(text.indexOf("needle").toLong(), found)
            assertTrue(readTextPage(file, found).text.startsWith("needle"))
            assertNull(findTextMatch(file, "needle", found + 1))
        }
    }
    @Test fun interruptedSearchStopsWithoutReadingEntireFile() {
        withFile("a".repeat(100000).toByteArray()) { file ->
            var checks = 0
            try { findTextMatch(file, "missing", 0) { if (++checks == 3) throw kotlinx.coroutines.CancellationException() }; fail("Expected cancellation") }
            catch (_: kotlinx.coroutines.CancellationException) { assertEquals(3, checks) }
        }
    }
    @Test fun emptyAndBinaryFilesAreDistinguished() {
        withFile(byteArrayOf()) { assertEquals("", readTextPage(it).text); assertFalse(readTextPage(it).hasMore) }
        withFile(byteArrayOf(0, 1, 2)) { try { readTextPage(it); fail("Binary must not render") } catch (_: IllegalArgumentException) {} }
    }
}
