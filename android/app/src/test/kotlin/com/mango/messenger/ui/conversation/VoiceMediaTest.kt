package com.mango.messenger.ui.conversation

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceMediaTest {
    @Test fun peaksSpanDecoderBuffersAndKeepPauseAndTrailingSample() {
        val bins = WaveformBins()
        bins.add(FloatArray(90), 8000)
        bins.add(FloatArray(230) { if (it == 90) -1f else 0f }, 8000)
        bins.add(floatArrayOf(0.25f), 8000)
        assertEquals(listOf(0, 64, 32), bins.values())
    }

    @Test fun largeClipsRemainBoundedAndRetainShortPeaks() {
        val bins = WaveformBins()
        bins.add(FloatArray(160 * 193) { if (it == 560) 1f else 0f }, 8000)
        assertEquals(96, bins.values().size)
        assertEquals(1, bins.values().count { it == 64 })
    }
}
