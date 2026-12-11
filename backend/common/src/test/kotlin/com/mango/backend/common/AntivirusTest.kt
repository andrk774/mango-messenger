package com.mango.backend.common

import java.io.DataInputStream
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.*
import org.junit.jupiter.api.Test

class AntivirusTest {
    private fun scan(reply: String?, timeout: Int = 2000) {
        ServerSocket(0).use { server ->
            val content = "Mango harmless attachment".repeat(5000).toByteArray()
            val worker = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 2000
                        val input = DataInputStream(socket.getInputStream())
                        val command = ByteArray(10); input.readFully(command)
                        assertEquals("zINSTREAM\u0000", command.toString(Charsets.US_ASCII))
                        val received = java.io.ByteArrayOutputStream()
                        while (true) {
                            val count = input.readInt(); if (count == 0) break
                            require(count in 1..65536)
                            val bytes = ByteArray(count); input.readFully(bytes); received.write(bytes)
                        }
                        assertContentEquals(content, received.toByteArray())
                        if (reply == null) Thread.sleep(400) else socket.getOutputStream().write(reply.toByteArray())
                    }
                }
            }
            try { Antivirus.scanAt(content.inputStream(), content.size.toLong(), "127.0.0.1", server.localPort, timeout) }
            finally { worker.join(1000) }
        }
    }

    @Test fun acceptsOnlyCompleteCleanReply() { scan("stream: OK\u0000") }
    @Test fun rejectsDetectedAndEncryptedFiles() {
        assertFailsWith<AppException.UnsupportedMediaType> { scan("stream: Eicar-Signature FOUND\u0000") }
        assertFailsWith<AppException.UnsupportedMediaType> { scan("stream: Heuristics.Encrypted.Zip FOUND\u0000") }
    }
    @Test fun unavailableOrMalformedScannerNeverAllowsFile() {
        for (reply in listOf("stream: OK", "stream: size limit ERROR\u0000", "other: OK\u0000", "x".repeat(5000)))
            assertFailsWith<AppException.Unavailable> { scan(reply) }
        assertFailsWith<AppException.Unavailable> { scan(null, 70) }
    }
}
