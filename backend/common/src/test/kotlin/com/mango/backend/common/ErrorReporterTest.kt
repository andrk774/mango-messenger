package com.mango.backend.common

import org.junit.jupiter.api.Test
import kotlin.test.*

class ErrorReporterTest {
    @Test fun `android report only includes code from first cause`() {
        val text="Mango Messenger Android 0.1\nAccount: private@example.test\nТип: java.lang.IllegalStateException\n  com.mango.messenger.Chat.send:34\n  java.lang.Thread.run:20\nТип: java.io.IOException\n  com.mango.messenger.Other.load:10\n"
        val report=assertNotNull(ErrorReporter.androidDiagnostic(text))
        assertEquals("java.lang.IllegalStateException",report.type)
        assertEquals(listOf("com.mango.messenger.Chat.send:34"),report.frames)
        assertNull(ErrorReporter.androidDiagnostic("ordinary support text"))
        assertNull(ErrorReporter.androidDiagnostic("Mango Messenger Android 1\nТип: Error with private message"))
    }
    @Test fun `throwable report excludes message and external frames`() {
        val error=IllegalStateException("private token value")
        error.stackTrace=arrayOf(StackTraceElement("com.mango.backend.tasks.Worker","run","secret-path.kt",4),StackTraceElement("external.Other","doWork","secret.kt",5))
        val report=ErrorReporter.fromThrowable(error)
        assertEquals(listOf("com.mango.backend.tasks.Worker.run:4"),report.frames)
        assertFalse(report.toString().contains("private"))
        assertFalse(report.toString().contains("secret"))
    }
    @Test fun `client metadata is bounded and source restricted`() {
        val event=CodeErrorEvent("TypeError","web",listOf("/web/app.js:1:2"))
        assertTrue(ErrorReporter.validClient(CodeErrorEnvelope("web",event)))
        assertFalse(ErrorReporter.validClient(CodeErrorEnvelope("worker",event)))
        assertFalse(ErrorReporter.validClient(CodeErrorEnvelope("web",event.copy(frames=List(13){"/web/app.js:1:2"}))))
        assertFalse(ErrorReporter.validClient(CodeErrorEnvelope("web",event.copy(frames=listOf("https://example.test/?private=value")))))
        assertFalse(ErrorReporter.validClient(CodeErrorEnvelope("web",event.copy(type="Error: private text"))))
    }
}
