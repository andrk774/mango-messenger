package com.mango.backend.common

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Private ClamAV INSTREAM client. No request can choose its destination. */
object Antivirus {
    @Volatile private var settings = ScannerSettings(".", true)
    fun configure(config: AppConfig) {
        settings = ScannerSettings(config.storage.directory,
            config.federation.mango != null || config.federation.mode == FederatedAuthConfig.Mode.ECOSYSTEM)
    }
    fun policy(): ScannerSettings = settings

    private val slots = Semaphore(3)
    private val deadlines = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "antivirus-deadline").apply { isDaemon = true }
    }
    private const val MAX_BYTES = 1024L * 1024 * 1024

    fun scan(bytes: ByteArray) = bytes.inputStream().use { scan(it, bytes.size.toLong()) }

    fun scan(input: InputStream, size: Long) {
        if (System.getenv("MANGO_ANTIVIRUS_MODE") == "disabled") {
            if (System.getenv("MANGO_ENV") in setOf("TEST", "LOCAL")) return
            throw AppException.Unavailable("Антивирусная проверка не настроена")
        }
        val s = settings.current()
        scanAt(input,size,s.target.substringBeforeLast(':'),s.target.substringAfterLast(':').toInt(),s.timeout*1000)
    }

    internal fun scanAt(input: InputStream, size: Long, host: String, port: Int, timeoutMs: Int = 45_000) {
        if (size < 0 || size > MAX_BYTES) throw AppException.PayloadTooLarge("Файл превышает предел антивирусной проверки")
        if (!slots.tryAcquire()) throw AppException.Unavailable("Антивирус занят; повторите загрузку позже")
        try {
            Socket().use { socket ->
                val deadline = deadlines.schedule({ runCatching { socket.close() } }, timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                try {
                    socket.connect(InetSocketAddress(host, port), minOf(3000, timeoutMs))
                    socket.soTimeout = timeoutMs
                    val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
                    out.write("zINSTREAM\u0000".toByteArray(Charsets.US_ASCII))
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > size || total > MAX_BYTES) throw AppException.PayloadTooLarge("Размер файла изменился во время проверки")
                        if (count > 0) { out.writeInt(count); out.write(buffer, 0, count) }
                    }
                    check(total == size) { "Incomplete scan input" }
                    out.writeInt(0)
                    out.flush()
                    val incoming = BufferedInputStream(socket.getInputStream())
                    val response = StringBuilder()
                    var terminated = false
                    repeat(4096) {
                        if (!terminated) {
                            val next = incoming.read()
                            check(next >= 0) { "Incomplete scan reply" }
                            if (next == 0) terminated = true else response.append(next.toChar())
                        }
                    }
                    check(terminated) { "Scan reply too long" }
                    if (response.toString() == "stream: OK") return
                    if (response.startsWith("stream: ") && response.endsWith(" FOUND"))
                        throw AppException.UnsupportedMediaType("Файл не прошёл антивирусную проверку")
                    throw AppException.Unavailable("Антивирусная проверка не завершена; повторите загрузку позже")
                } finally { deadline.cancel(false) }
            }
        } catch (e: AppException) { throw e }
        catch (_: Exception) { throw AppException.Unavailable("Антивирусная проверка временно недоступна; повторите загрузку позже") }
        finally { slots.release() }
    }
}
