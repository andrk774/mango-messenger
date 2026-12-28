package com.mango.messenger.ui.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveGifTest {
    private val header = "GIF89a".toByteArray() + byteArrayOf(
        1,0,1,0, -128,0,0, 0,0,0, -1,-1,-1
    )
    private val frame = byteArrayOf(44, 0,0,0,0, 1,0,1,0,0, 2,2,68,1,0)
    private val end = byteArrayOf(59)
    private fun rejected(data: ByteArray) = runCatching { checkLiveGif(data) }.isFailure

    @Test fun acceptsCompleteFramesAndRejectsTruncation() {
        val sticker = header + frame + frame + end
        checkLiveGif(sticker)
        for (size in sticker.indices) assertTrue(rejected(sticker.copyOf(size)))
        assertTrue(rejected(sticker + 0))
        assertTrue(rejected(header + end))
    }

    @Test fun rejectsOversizeAndOutOfBoundsFrames() {
        val huge = header.copyOf().apply { this[7] = 9 }
        assertTrue(rejected(huge + frame + end))
        val shifted = frame.copyOf().apply { this[1] = 1 }
        assertTrue(rejected(header + shifted + end))
        val oversized = (1..201).fold(header) { data, _ -> data + frame }
        assertTrue(rejected(oversized + end))
    }

    @Test fun validatesExportedFileNameAndStreamLimit() {
        assertTrue(liveFileName.matches("mango-live-gift-box.gif"))
        assertFalse(liveFileName.matches("../../mango-live-kid.gif"))
        assertFalse(liveFileName.matches("mango-live-.gif"))
        assertFalse(liveFileName.matches("mango-live-kid.gif.exe"))
        assertEquals(4, ByteArray(4).inputStream().readLiveBytes(4).size)
        assertTrue(runCatching { ByteArray(5).inputStream().readLiveBytes(4) }.isFailure)
    }

    @Test fun doesNotRestartOnRecompositionOrFocusChange() {
        val playback = LivePlayback()
        fun state(visible: Boolean, tap: Boolean = false) = playback.update(visible, "once", false, tap)
        assertEquals(LivePlayback.Action.KEEP, state(false))
        assertEquals(LivePlayback.Action.ONCE, state(true))
        assertEquals(LivePlayback.Action.KEEP, state(true))
        assertEquals(LivePlayback.Action.STOP, state(false))
        assertEquals(LivePlayback.Action.STOP, state(true))
        assertEquals(LivePlayback.Action.ONCE, state(true, tap = true))
        assertEquals(LivePlayback.Action.ONCE, state(true, tap = true))
        assertEquals(LivePlayback.Action.STOP, state(false))
        assertEquals(LivePlayback.Action.KEEP, state(false, tap = true))
    }

    @Test fun honorsPowerSaverAndManualReplayWhileVisible() {
        val playback = LivePlayback()
        fun state(mode: String, limited: Boolean = false, tap: Boolean = false) =
            playback.update(true, mode, limited, tap)
        assertEquals(LivePlayback.Action.LOOP, state("loop"))
        assertEquals(LivePlayback.Action.KEEP, state("loop"))
        assertEquals(LivePlayback.Action.STOP, state("loop", limited = true))
        assertEquals(LivePlayback.Action.ONCE, state("loop", limited = true, tap = true))
        assertEquals(LivePlayback.Action.KEEP, state("save"))
        assertEquals(LivePlayback.Action.ONCE, state("save", tap = true))
        assertEquals(LivePlayback.Action.LOOP, state("loop"))
        assertEquals(LivePlayback.Action.ONCE, state("once"))
        assertEquals(LivePlayback.Action.STOP, state("save"))
    }
}
