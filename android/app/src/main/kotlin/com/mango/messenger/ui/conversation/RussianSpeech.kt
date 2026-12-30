package com.mango.messenger.ui.conversation

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class LocalSpeechFailure(val notice: String) : Exception(notice)

internal data class SpeechWeight(val path: String, val bytes: Long, val sha256: String) {
    fun file(dir: File) = File(dir, path.substringAfterLast('/'))

    // Never give unverified weights to the native runtime, including after a restart.
    suspend fun valid(dir: File): Boolean {
        val file = file(dir)
        if (!file.isFile || file.length() != bytes) return false
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { source ->
            val block = ByteArray(32 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = source.read(block)
                if (n < 0) break
                hash.update(block, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    suspend fun install(dir: File, source: InputStream) {
        val stage = File(dir, "staging").apply { mkdirs() }
        val temp = file(stage)
        try {
            var total = 0L
            temp.outputStream().use { dest ->
                val block = ByteArray(32 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = source.read(block)
                    if (n < 0) break
                    total += n
                    check(total <= bytes)
                    dest.write(block, 0, n)
                }
            }
            check(valid(stage))
            currentCoroutineContext().ensureActive()
            check(temp.renameTo(file(dir)))
        } finally {
            temp.delete()
        }
    }
}

// Blocking OkHttp reads need an explicit cancellation signal even if the server
// has stopped responding. Keep the watcher alive until the body has been closed.
internal suspend fun SpeechWeight.download(dir: File, call: Call) = coroutineScope {
    val watcher = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { call.cancel() }
    }
    try {
        call.execute().use { response ->
            check(response.isSuccessful && response.request.url.isHttps)
            val body = checkNotNull(response.body)
            check(body.contentLength() == -1L || body.contentLength() == bytes)
            install(dir, body.byteStream())
        }
    } catch (failure: java.io.IOException) {
        currentCoroutineContext().ensureActive()
        throw failure
    } finally {
        watcher.cancel()
    }
}

internal object RussianSpeech {
    private const val REVISION = "e18123ee13f694036a1eea82eb43f9895387cb59"
    private const val ROOT = "https://huggingface.co/alphacep/vosk-model-small-streaming-ru/resolve/$REVISION/"
    private val weights = listOf(
        SpeechWeight("am-onnx/encoder.int8.onnx", 26214060, "e0db705e94ec35d803b1df4f40cda23d064e1142977c80ab288430b109777a9d"),
        SpeechWeight("am-onnx/decoder.onnx", 2093080, "89b3088a9e20e1ef7f2e85ce1a3478afe6a9c4ac57369cabcc4beb8e95328ea0"),
        SpeechWeight("am-onnx/joiner.int8.onnx", 259417, "b55784b071ab7512eab4c7c44e4f5478284ef33c83562cc6a249b972515a31e5"),
        SpeechWeight("lang/tokens.txt", 6388, "93bbbc0bae6b78c0bbb743d4aa9fded3bb5ff3aac5f0200e3a769a5a05e0fdf6"),
    )
    private val lock = Mutex()
    // This client is intentionally separate from all session and media clients.
    private val installer by lazy {
        OkHttpClient.Builder().followSslRedirects(false).callTimeout(3, TimeUnit.MINUTES).build()
    }
    private fun directory(context: Context) = File(context.noBackupFilesDir, "speech/$REVISION")

    suspend fun prepare(context: Context, allowDownload: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val dir = directory(context)
            for (weight in weights) {
                if (weight.valid(dir)) continue
                if (!allowDownload) return@withLock false
                val request = Request.Builder().url(ROOT + weight.path).build()
                weight.download(dir, installer.newCall(request))
            }
            true
        }
    }

    suspend fun recognize(context: Context, data: ByteArray): String = withContext(Dispatchers.Default) {
        require(data.size in 1..MAX_AUDIO)
        lock.withLock {
            val dir = directory(context)
            check(weights.all { it.valid(dir) })
            val config = OnlineRecognizerConfig(
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = weights[0].file(dir).path,
                        decoder = weights[1].file(dir).path,
                        joiner = weights[2].file(dir).path,
                    ),
                    tokens = weights[3].file(dir).path,
                    numThreads = 2, debug = false, provider = "cpu",
                ),
                enableEndpoint = false, decodingMethod = "greedy_search",
            )
            val engine = OnlineRecognizer(config = config)
            try {
                val stream = engine.createStream()
                try {
                    suspend fun drain() {
                        while (engine.isReady(stream)) {
                            currentCoroutineContext().ensureActive()
                            engine.decode(stream)
                        }
                    }
                    val rate = decodeVoice(data) { pcm, hz ->
                        // sherpa-onnx resamples the native PCM stream to the model's 16 kHz.
                        stream.acceptWaveform(pcm, hz)
                        drain()
                    }
                    stream.acceptWaveform(FloatArray(rate / 2), rate)
                    stream.inputFinished()
                    drain()
                    engine.getResult(stream).text.trim().ifEmpty { "Речь не обнаружена" }
                } finally { stream.release() }
            } finally { engine.release() }
        }
    }

    const val MAX_AUDIO = 20 * 1024 * 1024
}

// The extractor receives only the already authorized bytes and cannot follow network URLs.
private class VoiceBytes(private val bytes: ByteArray) : MediaDataSource() {
    override fun close() = Unit
    override fun getSize() = bytes.size.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= bytes.size) return -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
}

internal fun monoVoice(pcm: ByteBuffer, channels: Int): FloatArray {
    require(channels in 1..2 && pcm.remaining() % (channels * 2) == 0)
    pcm.order(ByteOrder.LITTLE_ENDIAN)
    return FloatArray(pcm.remaining() / (channels * 2)) {
        val left = pcm.short.toInt()
        if (channels == 1) left / 32768f else (left + pcm.short) / 65536f
    }
}

internal suspend fun decodeVoice(data: ByteArray, accept: suspend (FloatArray, Int) -> Unit): Int {
    val source = MediaExtractor()
    try {
        source.setDataSource(VoiceBytes(data))
        val track = (0 until source.trackCount).first {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        source.selectTrack(track)
        val format = source.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var eof = false
            var rate = 0
            var frames = 0L
            var idle = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!eof) {
                    val i = codec.dequeueInputBuffer(10_000L)
                    if (i >= 0) {
                        val size = source.readSampleData(checkNotNull(codec.getInputBuffer(i)), 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eof = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, source.sampleTime, 0)
                            source.advance()
                        }
                    }
                }
                val i = codec.dequeueOutputBuffer(info, 10_000L)
                check(++idle < 500)
                if (i < 0) continue
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        idle = 0
                        val out = codec.outputFormat
                        val hz = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        require(hz in 8000..96000 && (rate == 0 || rate == hz))
                        rate = hz
                        require(!out.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                            out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                        val buffer = checkNotNull(codec.getOutputBuffer(i))
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val mono = monoVoice(buffer, out.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        frames += mono.size
                        if (frames > 300L * hz) throw LocalSpeechFailure("Выберите запись до пяти минут.")
                        accept(mono, hz)
                    }
                } finally { codec.releaseOutputBuffer(i, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            check(frames > 0)
            return rate
        } finally { codec.release() }
    } finally { source.release() }
}
