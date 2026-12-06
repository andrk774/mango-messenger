package com.mango.messenger.ui.settings

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class MediaCacheTest {
    @get:Rule val temp=TemporaryFolder()
    private fun write(path:String)=File(temp.root,path).apply {parentFile.mkdirs();writeText("keep-me")}
    @Test fun `clear removes only downloaded copies preserving drafts queue and keys`() {
        val media=write("cache/attachments/99cf4774-1a6e-4db4-a75e-7f1205f9faec/photo.jpg")
        val decrypted=write("cache/attachments/e2ee-123456/photo.jpg")
        val protected=listOf("cache/attachments/voice/draft.m4a","cache/attachments/video/draft.mp4",
            "files/attachments/outgoing/queued","files/e2ee/vault","databases/mango.db",
            "cache/other/temp","cache/attachments/unknown/keep").map(::write)
        assertEquals(2,downloadedCacheFiles(File(temp.root,"cache")).size)
        assertEquals(0,clearDownloadedCache(File(temp.root,"cache")))
        assertFalse(media.exists());assertFalse(decrypted.exists())
        protected.forEach {assertEquals("keep-me",it.readText())}
    }
    @Test fun `directory links cannot escape the media cache`() {
        val original=write("private/original")
        val cache=File(temp.root,"cache").apply {mkdirs()}
        // On Windows without symlink privileges this test is skipped by the runner explicitly.
        try {Files.createSymbolicLink(File(cache,"attachments").toPath(),original.parentFile.toPath())}
        catch(e:java.nio.file.FileSystemException){org.junit.Assume.assumeNoException(e)}
        assertTrue(downloadedCacheFiles(cache).isEmpty())
        clearDownloadedCache(cache)
        assertEquals("keep-me",original.readText())
    }
}
