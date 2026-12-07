package com.mango.core.data.e2ee

import com.mango.core.network.e2ee.*
import io.mockk.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class E2eeSessionBindingTest {
    private val store = mockk<MlsLocalStore>()
    private val remote = mockk<E2eeRemoteDataSource>()
    private val binding = E2eeSessionBinding(store, remote)
    private val challenge = E2eeSessionChallenge("session", "nonce")

    private fun existingKey() {
        coEvery { store.existingIdentity("alice") } returns buildJsonObject {
            put("account_id", "alice"); put("device_id", "device"); put("signing_key", "key")
        }
        coEvery { remote.sessionChallenge() } returns challenge
        coEvery { store.apply("alice", "session_proof", any(), any(), any(), any(), any(), any()) } returns
            buildJsonObject { put("signature", "proof") }
        coEvery { remote.register("device", "key", challenge, "proof") } returns E2eeDevice("alice", "device", "key")
    }

    @Test fun newLoginProvesExistingKeyAndRetriesOnlyOnce() = runTest {
        existingKey()
        var attempts = 0
        assertEquals("delivered", binding.execute("alice") {
            if (++attempts == 1) throw E2eeHttpException(403, true)
            "delivered"
        })
        assertEquals(2, attempts)
        coVerify(exactly = 1) { remote.register("device", "key", challenge, "proof") }
        coVerify(exactly = 0) { store.initialize(any()) }
    }

    @Test fun ordinaryDenialDoesNotAttemptEnrollment() = runTest {
        for (status in listOf(401, 403, 429)) {
            val denied = E2eeHttpException(status)
            val result = runCatching { binding.execute("alice") { throw denied } }
            assertSame(denied, result.exceptionOrNull())
        }
        coVerify(exactly = 0) { remote.sessionChallenge() }
        coVerify(exactly = 0) { store.initialize(any()) }
    }

    @Test fun revokedDeviceCannotRetryOperationOrGenerateReplacementIdentity() = runTest {
        existingKey()
        val revoked = E2eeHttpException(403)
        coEvery { remote.register(any(), any(), any(), any()) } throws revoked
        var attempts = 0
        val result = runCatching { binding.execute("alice") { attempts++; throw E2eeHttpException(403, true) } }
        assertSame(revoked, result.exceptionOrNull())
        assertEquals(1, attempts)
        coVerify(exactly = 0) { store.initialize(any()) }
    }

    @Test fun repeatedBindingErrorDoesNotLoop() = runTest {
        existingKey()
        var attempts = 0
        val result = runCatching { binding.execute("alice") { attempts++; throw E2eeHttpException(403, true) } }
        assertTrue(result.exceptionOrNull() is E2eeHttpException)
        assertEquals(2, attempts)
        coVerify(exactly = 1) { remote.sessionChallenge() }
    }

    @Test fun mismatchedRegistrationResponseStopsRetry() = runTest {
        existingKey()
        coEvery { remote.register(any(), any(), any(), any()) } returns E2eeDevice("mallory", "device", "key")
        var attempts = 0
        assertTrue(runCatching { binding.execute("alice") { attempts++; throw E2eeHttpException(403, true) } }.isFailure)
        assertEquals(1, attempts)
    }
}
