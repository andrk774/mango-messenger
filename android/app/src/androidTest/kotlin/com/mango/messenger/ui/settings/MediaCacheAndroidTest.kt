package com.mango.messenger.ui.settings

import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MediaCacheAndroidTest {
    @Test fun cleanupDoesNotFollowAndroidSymbolicLinks() {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "cache-safety-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val outside = File(root, "private").apply { mkdirs() }
            val original = File(outside, "source").apply { writeText("preserve") }
            val cache = File(root, "cache").apply { mkdirs() }
            val attachments = File(cache, "attachments")
            Os.symlink(outside.path, attachments.path)
            assertTrue(downloadedCacheFiles(cache).isEmpty())
            assertEquals(0, clearDownloadedCache(cache))
            assertEquals("preserve", original.readText())
            assertTrue(attachments.delete())
            attachments.mkdirs()
            val folder = File(attachments, "99cf4774-1a6e-4db4-a75e-7f1205f9faec").apply { mkdirs() }
            val link = File(folder, "linked")
            Os.symlink(outside.path, link.path)
            val downloaded = File(folder, "download.jpg").apply { writeText("copy") }
            assertEquals(listOf(downloaded.canonicalFile), downloadedCacheFiles(cache))
            assertEquals(0, clearDownloadedCache(cache))
            assertFalse(downloaded.exists())
            assertEquals("preserve", original.readText())
            assertTrue(link.delete())
        } finally {
            // Remove symlinks before recursively deleting this isolated fixture.
            File(root, "cache/attachments/99cf4774-1a6e-4db4-a75e-7f1205f9faec/linked").delete()
            val attachments = File(root, "cache/attachments")
            if (attachments.canonicalFile != attachments.absoluteFile) attachments.delete()
            root.deleteRecursively()
        }
    }
}
