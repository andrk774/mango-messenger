package com.mango.messenger.push

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mango.core.database.MangoDatabase
import com.mango.core.datastore.SettingsStore
import com.mango.core.datastore.UserSettings
import com.mango.core.network.auth.SessionManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class NotifierTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = mockk<MangoDatabase>(relaxed = true)
    private val settings = mockk<SettingsStore>()
    private val session = mockk<SessionManager>()
    private val notifier = Notifier(context, database, settings, session)

    private fun activeAccount() {
        coEvery { session.restore() } returns true
        coEvery { session.currentUserId() } returns "owner"
        coEvery { database.userDao().currentUserId() } returns "owner"
        every { settings.settings } returns flowOf(UserSettings())
    }

    private fun reminder(due: Long? = System.currentTimeMillis()) {
        activeAccount()
        every { session.currentAccessToken() } returns "test-access"
        coEvery { database.taskDao().findById("task") } returns mockk {
            every { title } returns "Test reminder"
            every { createdBy } returns "owner"
            every { deletedAt } returns null
            every { status } returns com.mango.core.model.TaskStatus.TODO
            every { remindAt } returns due
        }
        notifier.createChannels()
    }

    @Test
    fun `delayed message after logout does not access account data`() = runTest {
        coEvery { session.restore() } returns false
        notifier.showMessage("old-conversation", "old-message")
        verify(exactly = 0) { database.conversationDao() }
        assertNoNotifications()
    }

    @Test
    fun `delayed reminder after logout does not access account data`() = runTest {
        coEvery { session.restore() } returns false
        notifier.showReminder("old-task")
        verify(exactly = 0) { database.taskDao() }
        assertNoNotifications()
    }

    @Test
    fun `reminder for missing task does not create a generic notification`() = runTest {
        activeAccount()
        coEvery { database.taskDao().findById("old-task") } returns null
        notifier.showReminder("old-task")
        assertNoNotifications()
    }

    private fun assertNoNotifications() {
        val manager = context.getSystemService(NotificationManager::class.java)
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    fun `active session can display a reminder`() = runTest {
        reminder()
        notifier.showReminder("task")
        val manager = context.getSystemService(NotificationManager::class.java)
        assertEquals(1, manager.activeNotifications.size)
    }

    @Test
    fun `session revoked while preparing reminder prevents posting`() = runTest {
        reminder()
        every { session.currentAccessToken() } returns null
        notifier.showReminder("task")
        assertNoNotifications()
    }

    @Test fun `cancelled and rescheduled reminders stay silent`() = runTest {
        reminder(null)
        notifier.showReminder("task")
        reminder(System.currentTimeMillis() + 3600000)
        notifier.showReminder("task")
        assertNoNotifications()
    }

    @Test fun `replayed reminder does not notify twice`() = runTest {
        reminder()
        coEvery { database.notificationDao().insertIfAbsent(any()) } returns -1L
        notifier.showReminder("task")
        assertNoNotifications()
    }

    @Test fun `different local account cannot display a reminder`() = runTest {
        reminder()
        coEvery { database.userDao().currentUserId() } returns "another"
        notifier.showReminder("task")
        assertNoNotifications()
    }
}
