package com.mango.core.network

import com.mango.core.common.AppError
import com.mango.core.common.Outcome
import com.mango.core.network.api.AttachmentsApi
import com.mango.core.network.api.BlobTransferApi
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit

class TusUploadTest {
    @get:Rule val temp = TemporaryFolder()
    private val path = "/v1/attachments/test/content?expires=1&signature=dummy"
    private val chunk = 1024 * 1024
    private val data = ByteArray(chunk + 31) { (it % 251).toByte() }

    private fun scenario(block: suspend (MockWebServer, suspend () -> Outcome<Unit>) -> Unit) {
        val file = temp.newFile().apply { writeBytes(data) }
        val server = MockWebServer()
        server.start()
        try {
            val retrofit = Retrofit.Builder().baseUrl(server.url("/")).build()
            val source = AttachmentsRemoteDataSource(retrofit.create(AttachmentsApi::class.java),
                retrofit.create(BlobTransferApi::class.java))
            runBlocking { block(server) { source.upload(path, file, "video/mp4") } }
        } finally { server.close() }
    }

    private fun position(offset: Int) = MockResponse.Builder().code(204)
        .setHeader("Tus-Resumable", "1.0.0")
        .setHeader("Upload-Length", data.size.toString())
        .setHeader("Upload-Offset", offset.toString()).build()

    @Test fun resumesExactlyAtCommittedOffset() = scenario { server, upload ->
        server.enqueue(position(chunk))
        server.enqueue(position(data.size))
        assertTrue(upload() is Outcome.Success)
        val head = server.takeRequest()
        assertEquals("HEAD", head.method)
        assertEquals("1.0.0", head.headers["Tus-Resumable"])
        assertNull(head.headers["Authorization"])
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals(chunk.toString(), patch.headers["Upload-Offset"])
        assertEquals("application/offset+octet-stream", patch.headers["Content-Type"])
        assertArrayEquals(data.copyOfRange(chunk, data.size), patch.body!!.toByteArray())
    }

    @Test fun doesNotPutWhenOffsetIsWrong() = scenario { server, upload ->
        server.enqueue(position(0))
        server.enqueue(position(5))
        server.enqueue(MockResponse.Builder().code(204).build())
        val result = upload()
        assertTrue(result is Outcome.Failure && result.error is AppError.Network)
        assertEquals(2, server.requestCount)
    }

    @Test fun expiredUrlTriggersTicketRefresh() = scenario { server, upload ->
        server.enqueue(MockResponse.Builder().code(403).build())
        server.enqueue(MockResponse.Builder().code(204).build())
        val result = upload()
        assertTrue(result is Outcome.Failure && result.error is AppError.Timeout)
        assertEquals(1, server.requestCount)
    }

    @Test fun legacyServerReceivesWholeFile() = scenario { server, upload ->
        server.enqueue(MockResponse.Builder().code(405).build())
        server.enqueue(MockResponse.Builder().code(204).build())
        assertTrue(upload() is Outcome.Success)
        assertEquals("HEAD", server.takeRequest().method)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertArrayEquals(data, request.body!!.toByteArray())
    }
}
