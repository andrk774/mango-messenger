package com.mango.core.sync

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.mango.core.common.NoOpLogger
import com.mango.core.data.session.AccountGuard
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class SyncWorkerTest {
    private val outbox = mockk<OutboxProcessor>()
    private val engine = mockk<SyncEngine>()
    private val guard = mockk<AccountGuard>()
    private val encrypted = mockk<com.mango.core.data.e2ee.EncryptedChatRepository>(relaxed = true)

    private fun worker() = SyncWorker(
        ApplicationProvider.getApplicationContext(), mockk<WorkerParameters>(relaxed = true),
        outbox, engine, NoOpLogger(), guard, encrypted,
    )

    @Test fun `cancelled outbox propagates cancellation without catchup`() = runTest {
        coEvery { guard.verifiedOwner() } returns "test-user"
        val cancelled = CancellationException("work stopped")
        coEvery { outbox.runUntilIdle(any()) } throws cancelled
        try { worker().doWork(); fail("Cancellation was swallowed") }
        catch (error: CancellationException) { assertSame(cancelled, error) }
        coVerify(exactly = 0) { engine.catchUp() }
    }

    @Test fun `cancelled catchup propagates cancellation`() = runTest {
        coEvery { guard.verifiedOwner() } returns "test-user"
        coEvery { outbox.runUntilIdle(any()) } returns OutboxRunResult(0, 0, 0)
        val cancelled = CancellationException("network stopped")
        coEvery { engine.catchUp() } throws cancelled
        try { worker().doWork(); fail("Cancellation was swallowed") }
        catch (error: CancellationException) { assertSame(cancelled, error) }
    }

    @Test fun `ordinary transient error still retries`() = runTest {
        coEvery { guard.verifiedOwner() } returns "test-user"
        coEvery { outbox.runUntilIdle(any()) } throws java.io.IOException("offline")
        assertEquals(ListenableWorker.Result.retry(), worker().doWork())
    }

    @Test fun `incomplete incoming sync retries even with an empty outbox`() = runTest {
        coEvery { guard.verifiedOwner() } returns "test-user"
        coEvery { outbox.runUntilIdle(any()) } returns OutboxRunResult(0, 0, 0)
        coEvery { outbox.hasPendingWork() } returns false
        coEvery { engine.catchUp() } returns com.mango.core.common.Outcome.Failure(
            com.mango.core.common.AppError.Server(503),
        )
        assertEquals(ListenableWorker.Result.retry(), worker().doWork())
    }
}
