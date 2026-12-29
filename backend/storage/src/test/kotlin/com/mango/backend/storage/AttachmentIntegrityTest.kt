package com.mango.backend.storage

import com.mango.backend.common.AppException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class AttachmentIntegrityTest {
    @TempDir lateinit var root: Path
    private val key = "att/object"
    private val good = "clean".toByteArray()

    @Test fun harmlessControlMarkerNeverReplacesTheCleanObject() {
        val marker = "MANGO TEST ONLY".toByteArray()
        val storage = FileSystemBlobStorage(root) { stream, _ ->
            if (stream.readBytes().contentEquals(marker)) throw AppException.UnsupportedMediaType("fixture marker")
        }
        val accepted = storage.write(key, good.inputStream(), 100)
        assertFailsWith<AppException.UnsupportedMediaType> {
            storage.write(key, marker.inputStream(), 100)
        }
        assertContentEquals(good, storage.openVerified(key, accepted.sizeBytes, accepted.sha256Hex)!!.use { it.readBytes() })
    }

    @Test fun quarantineBlocksEveryByteAndCleansUpOnFailure() {
        lateinit var storage: FileSystemBlobStorage
        storage = FileSystemBlobStorage(root) { stream, length ->
            assertNull(storage.open(key))
            assertNull(storage.openVerified(key, length, null))
            assertContentEquals(good, stream.readBytes())
            throw AppException.Unavailable("scanner busy")
        }
        assertFailsWith<AppException.Unavailable> { storage.write(key, good.inputStream(), 10) }
        assertNull(storage.open(key))
        Files.list(root.resolve("att")).use { assertEquals(0L, it.count()) }
    }

    @Test fun failedValidationNeverReplacesAcceptedObject() {
        val storage = FileSystemBlobStorage(root) { _, _ -> }
        val accepted = storage.write(key, good.inputStream(), 10)
        assertFailsWith<AppException.BadRequest> {
            storage.writeValidated(key, "other".byteInputStream(), 10) { pending ->
                assertNotEquals(accepted.sha256Hex, pending.sha256Hex)
                throw AppException.BadRequest("checksum mismatch")
            }
        }
        assertContentEquals(good, storage.openVerified(key, accepted.sizeBytes, accepted.sha256Hex)!!.use { it.readBytes() })
    }

    @Test fun sameNameAndSizeNeverTransferApproval() {
        val storage = FileSystemBlobStorage(root) { _, _ -> }
        val original = storage.write(key, good.inputStream(), 10)
        val reader = storage.openVerified(key, original.sizeBytes, original.sha256Hex)!!
        storage.write(key, "other".byteInputStream(), 10)
        assertContentEquals(good, reader.use { it.readBytes() })
        assertFailsWith<AppException.Unavailable> { storage.openVerified(key, original.sizeBytes, original.sha256Hex) }
        assertFailsWith<AppException.Unavailable> { storage.openVerified(key, 0, original.sha256Hex) }
    }

    @Test fun legacyObjectRequiresSuccessfulScanEveryTime() {
        var scans = 0
        val storage = FileSystemBlobStorage(root) { input, length ->
            assertEquals(good.size.toLong(), length)
            assertContentEquals(good, input.readBytes())
            if (++scans == 3) throw AppException.UnsupportedMediaType("blocked")
        }
        storage.write(key, good.inputStream(), 10)
        assertContentEquals(good, storage.openVerified(key, 5, null)!!.use { it.readBytes() })
        assertFailsWith<AppException.UnsupportedMediaType> { storage.openVerified(key, 5, null) }
        assertEquals(3, scans)
    }

    @Test fun displayNameRevealsDirectionChangesAndKeepsActualExtension() {
        assertEquals("report[U+202E]fdp.exe", AttachmentService.sanitizeFileName("report\u202Efdp.exe"))
        val name = AttachmentService.sanitizeFileName("x".repeat(249) + "\u2066.png")
        assertTrue(name.length <= 255)
        assertTrue(name.endsWith("[U+2066].png"))
    }
}
