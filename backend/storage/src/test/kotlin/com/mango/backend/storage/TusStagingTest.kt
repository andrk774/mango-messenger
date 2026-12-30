package com.mango.backend.storage

import com.mango.backend.common.AppException
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class TusStagingTest {
    @TempDir lateinit var root: Path
    private val id = UUID.randomUUID()
    private val now = Instant.parse("2026-01-01T00:00:00Z")

    @Test fun partialRollbackExpiryAndCrashRecovery() {
        val data = TusStaging(root)
        val chunk = byteArrayOf(1, 2, 3)
        assertEquals(3L, data.append(id, 0, 5, 3, chunk.inputStream(), now))
        assertFailsWith<AppException.PayloadTooLarge> { data.append(id, 3, 5, null, chunk.inputStream(), now) }
        assertFailsWith<AppException.BadRequest> { data.append(id, 3, 5, 2, byteArrayOf(0).inputStream(), now) }
        assertContentEquals(chunk, data.read(id).use { it.readBytes() })
        assertEquals(3L, TusStaging(root).offset(id, 5, now.plusSeconds(1000)))
        assertEquals(0L, data.offset(id, 5, now.plus(TusStaging.TTL)))
        data.append(id, 0, 3, 3, chunk.inputStream(), now)
        assertEquals(0L, data.offset(id, 3, now))
    }

    @Test fun simultaneousPatchesAreSerialized() = runBlocking {
        val data = TusStaging(root)
        val results = List(8) {
            async {
                data.locked(id, now) {
                    if (data.offset(id, 5, now) != 0L) false
                    else { data.append(id, 0, 5, 1, byteArrayOf(1).inputStream(), now); true }
                }
            }
        }.awaitAll()
        assertEquals(1, results.count { it })
    }
}
