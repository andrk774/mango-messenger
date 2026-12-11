package com.mango.backend.storage

import com.mango.backend.common.AppException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class AntivirusQuarantineTest {
    @TempDir lateinit var root: Path

    @Test fun blockedOrUnavailableScanNeverPublishesOrReplacesBytes() {
        val good = "original accepted file".toByteArray()
        var reject: RuntimeException? = null
        val storage = FileSystemBlobStorage(root) { _, _ -> reject?.let { throw it } }
        storage.write("att/accepted", good.inputStream(), 100)
        for (error in listOf(AppException.Unavailable("offline"), AppException.UnsupportedMediaType("blocked"))) {
            reject = error
            assertFails { storage.write("att/accepted", "replacement".byteInputStream(),100) }
            assertFails { storage.write("att/new", "new file".byteInputStream(),100) }
            assertContentEquals(good, storage.open("att/accepted")!!.use { it.readBytes() })
            assertNull(storage.open("att/new"))
            Files.list(root.resolve("att")).use { assertEquals(listOf("accepted"),it.map { p -> p.fileName.toString() }.toList()) }
        }
    }
}
