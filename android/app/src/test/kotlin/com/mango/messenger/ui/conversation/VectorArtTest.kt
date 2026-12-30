package com.mango.messenger.ui.conversation

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class VectorArtTest {
    private val assets = File("src/main/assets/motion")

    @Test fun eachExportMatchesExactlyOneLocalVector() {
        assertEquals(VectorArt.entries.size, VectorArt.entries.distinctBy { it.byteCount }.size)
        for (art in VectorArt.entries) {
            val bytes = File(assets, "${art.id}.gif").readBytes()
            assertEquals(256, checkLiveGif(bytes))
            assertEquals(art, VectorArt.identify(bytes))
            assertTrue(liveFileName.matches("mango-live-winter-${art.id}.gif"))
            assertTrue(File(assets, "${art.id}.json").isFile)
        }
    }

    @Test fun unrelatedGifAndModifiedExportMustUseNormalDecoder() {
        assertNull(VectorArt.identify(byteArrayOf()))
        VectorArt.entries.forEach { art ->
            val bytes = File(assets, "${art.id}.gif").readBytes()
            bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            assertNull(VectorArt.identify(bytes))
            assertNull(VectorArt.identify(bytes.copyOf(bytes.size - 1)))
        }
    }
}
