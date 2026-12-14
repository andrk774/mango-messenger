package com.mango.backend.common

import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ScannerSettingsTest {
    @Test
    fun selectionSurvivesRestartAndCannotOverrideShared(@TempDir dir: Path) {
        val env = mapOf("MANGO_ANTIVIRUS_TARGETS" to "local-av:3310")
        val user = ScannerSelection("local-av:3310", 60)
        val standalone = ScannerSettings(dir.toString(), false, env::get)
        standalone.save(user)
        assertEquals(user, ScannerSettings(dir.toString(), false, env::get).current())
        assertFailsWith<AppException.Validation> { standalone.save(user.copy(timeout = 360)) }
        assertFailsWith<AppException.Validation> { standalone.probe(user.copy(target = "other:3310")) }
        val shared = ScannerSettings(dir.toString(), true, env::get)
        assertEquals("mango-antivirus:3310", shared.current().target)
        assertFalse("targets" in shared.info())
        assertFailsWith<AppException.Forbidden> { shared.save(user) }
        assertFailsWith<AppException.Forbidden> { shared.probe(user) }
        assertEquals(user, standalone.current())
        val stale = ScannerSettings(dir.toString(), false) { null }
        assertFailsWith<AppException.Unavailable> { stale.current() }
        assertEquals("true", stale.info()["invalid"].toString())
    }

    @Test
    fun serverScopeTakesPrecedence(@TempDir dir: Path) {
        val settings = ScannerSettings(dir.toString(), false) {
            if (it == "MANGO_ANTIVIRUS_SCOPE") "shared" else null
        }
        assertTrue(settings.shared)
    }
}
