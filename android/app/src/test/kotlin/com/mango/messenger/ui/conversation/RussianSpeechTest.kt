package com.mango.messenger.ui.conversation

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RussianSpeechTest {
    @get:Rule val temp = TemporaryFolder()

    private val fixture = SpeechWeight("lang/tokens.txt", 3,
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

    @Test fun cancelWhileWaitingForModelResponse() = runBlocking {
        val dir = temp.newFolder()
        val started = CompletableDeferred<Unit>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(Unit)
            val deadline = System.nanoTime() + 8_000_000_000L
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(10)
            throw java.io.IOException("Simulated stalled response")
        }.build()
        val call = client.newCall(Request.Builder().url("https://example.invalid/weights").build())
        val task = launch(Dispatchers.IO) { fixture.download(dir, call) }
        withTimeout(4000) {
            started.await()
            task.cancelAndJoin()
        }
        assertTrue(call.isCanceled())
        assertFalse(fixture.file(dir).exists())
    }

    @Test fun rejectIncompleteOversizedAndCorruptWeights() {
        val dir = temp.newFolder()
        for (bad in listOf("ab", "abcd", "xyz")) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { fixture.install(dir, bad.byteInputStream()) }
            }
            assertFalse(fixture.file(dir).exists())
        }
    }

    @Test fun verifyInstalledWeightsOnEveryLoad() = runBlocking {
        val dir = temp.newFolder()
        fixture.install(dir, "abc".byteInputStream())
        assertTrue(fixture.valid(dir))
        fixture.file(dir).writeText("abcde")
        assertFalse(fixture.valid(dir))
        fixture.file(dir).writeText("def")
        assertFalse(fixture.valid(dir))
    }

    @Test fun downmixStereoWithoutClippingOrIntegerOverflow() {
        val data = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        listOf(32767, 32767, -32768, -32768, 1234, -1234).forEach { data.putShort(it.toShort()) }
        data.flip()
        assertArrayEquals(floatArrayOf(32767f / 32768, -1f, 0f), monoVoice(data, 2), 0f)
        assertArrayEquals(floatArrayOf(0.5f), monoVoice(ByteBuffer.wrap(byteArrayOf(0, 64)), 1), 0f)
    }

    @Test fun rejectMalformedPcm() {
        assertThrows(IllegalArgumentException::class.java) { monoVoice(ByteBuffer.allocate(3), 1) }
        assertThrows(IllegalArgumentException::class.java) { monoVoice(ByteBuffer.allocate(6), 3) }
    }
}
