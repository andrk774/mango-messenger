package com.mango.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Тесты пользовательских настроек.
 *
 * Каждый тест получает свой файл DataStore: общее хранилище сделало бы тесты
 * зависимыми друг от друга — именно на этом тест и поймал исходную
 * реализацию, которая создавала DataStore внутри класса через делегат
 * с кэшированием по имени.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /**
     * Открывает хранилище, выполняет блок и корректно закрывает его.
     *
     * DataStore запрещает два активных экземпляра на один файл, поэтому
     * «перезапуск приложения» в тесте обязан начинаться с закрытия
     * предыдущего экземпляра — иначе падает с IllegalStateException.
     */
    private suspend fun <T> withSettings(
        file: File,
        block: suspend (SettingsStore, DataStore<Preferences>) -> T,
    ): T {
        val scope = CoroutineScope(UnconfinedTestDispatcher())
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
        return try {
            block(SettingsStore(dataStore), dataStore)
        } finally {
            scope.cancel()
        }
    }

    private fun file(name: String) = temporaryFolder.root.resolve("$name.preferences_pb")

    @Test fun `appearance and media preferences survive restart independently`() = runTest {
        val target=file("appearance-media")
        withSettings(target) {store,_->
            store.setMessageTextSize(20);store.setMessageColor(MessageColor.LILAC)
            store.setChatBackground(ChatBackground.SAND)
            store.setPhotoDownload(MediaDownloadMode.NEVER)
            store.setVideoDownload(MediaDownloadMode.WIFI)
            store.setVoiceDownload(MediaDownloadMode.ALWAYS)
            store.setMediaInRoaming(true)
        }
        withSettings(target) {store,_->
            val s=store.settings.first()
            assertEquals(20,s.messageTextSize);assertEquals(MessageColor.LILAC,s.messageColor)
            assertEquals(ChatBackground.SAND,s.chatBackground)
            assertEquals(MediaDownloadMode.NEVER,s.photoDownload)
            assertEquals(MediaDownloadMode.WIFI,s.videoDownload)
            assertEquals(MediaDownloadMode.ALWAYS,s.voiceDownload)
            assertTrue(s.mediaInRoaming);assertTrue(s.sendReadReceipts)
        }
    }

    @Test fun `media policy blocks cellular metered wifi roaming and offline correctly`() {
        val wifi=MediaNetwork(true,true,false,false)
        val mobile=MediaNetwork(true,false,true,false)
        assertTrue(MediaDownloadMode.WIFI.permits(wifi,false))
        assertFalse(MediaDownloadMode.WIFI.permits(mobile,false))
        assertFalse(MediaDownloadMode.WIFI.permits(wifi.copy(metered=true),false))
        for(mode in MediaDownloadMode.entries) {
            assertFalse(mode.permits(wifi.copy(connected=false),true))
            assertFalse(mode.permits(mobile.copy(roaming=true),false))
        }
        assertTrue(MediaDownloadMode.ALWAYS.permits(mobile,false))
        assertTrue(MediaDownloadMode.ALWAYS.permits(mobile.copy(roaming=true),true))
        assertFalse(MediaDownloadMode.NEVER.permits(wifi,true))
    }

    @Test fun `legacy wifi preference migrates without overriding explicit media choice`() = runTest {
        withSettings(file("migration")) {store,_->
            store.setAutoDownloadMediaOnWifiOnly(false)
            assertEquals(MediaDownloadMode.ALWAYS,store.settings.first().photoDownload)
            store.setPhotoDownload(MediaDownloadMode.NEVER)
            store.setAutoDownloadMediaOnWifiOnly(true)
            assertEquals(MediaDownloadMode.NEVER,store.settings.first().photoDownload)
            store.setMessageTextSize(99)
            assertEquals(22,store.settings.first().messageTextSize)
        }
    }

    @Test fun `chat background survives reopening settings`() = runTest {
        val target=file("background")
        withSettings(target) {store,_->store.setChatBackground(ChatBackground.MINT)}
        withSettings(target) {store,_->assertEquals(ChatBackground.MINT,store.settings.first().chatBackground)}
    }

    @Test
    fun `defaults are safe for privacy`() = runTest {
        withSettings(file("defaults")) { store, _ ->
            val settings = store.settings.first()

            assertEquals(ThemeMode.SYSTEM, settings.themeMode)
            assertFalse(settings.dynamicColorEnabled)
            assertTrue(settings.messageNotificationsEnabled)
            assertTrue(settings.taskNotificationsEnabled)
            assertTrue(
                "Текст доступен в уведомлении; экран блокировки использует скрытую publicVersion",
                settings.showMessagePreviewInNotification,
            )
            assertTrue(
                "Медиа по умолчанию только по Wi-Fi — экономия трафика пользователя",
                settings.autoDownloadMediaOnWifiOnly,
            )
            assertTrue(settings.sendReadReceipts)
            assertTrue(settings.sendTypingIndicator)
        }
    }

    @Test
    fun `theme mode survives restart of the application`() = runTest {
        val target = file("theme")

        withSettings(target) { store, _ -> store.setThemeMode(ThemeMode.DARK) }

        // Первый экземпляр закрыт — это и есть перезапуск приложения.
        withSettings(target) { store, _ ->
            assertEquals(ThemeMode.DARK, store.settings.first().themeMode)
        }
    }

    @Test
    fun `privacy toggles do not affect notification settings`() = runTest {
        withSettings(file("privacy")) { store, _ ->
            store.setSendReadReceipts(false)
            store.setSendTypingIndicator(false)

            val settings = store.settings.first()
            assertFalse(settings.sendReadReceipts)
            assertFalse(settings.sendTypingIndicator)
            assertTrue(
                "Остальные настройки не должны пострадать",
                settings.messageNotificationsEnabled,
            )
            assertTrue(settings.taskNotificationsEnabled)
        }
    }

    @Test
    fun `message preview can be enabled explicitly`() = runTest {
        val target = file("preview")

        withSettings(target) { store, _ ->
            store.setShowMessagePreviewInNotification(true)
        }
        withSettings(target) { store, _ ->
            assertTrue(store.settings.first().showMessagePreviewInNotification)
        }
    }

    @Test
    fun `explicitly hidden message preview survives reopening`() = runTest {
        val target = file("hidden-preview")
        withSettings(target) { store, _ -> store.setShowMessagePreviewInNotification(false) }
        withSettings(target) { store, _ -> assertFalse(store.settings.first().showMessagePreviewInNotification) }
    }

    @Test
    fun `watch mirroring does not affect phone alerts or previews`() = runTest {
        val target = file("mirror")
        withSettings(target) { store, _ -> store.setMirrorMessageNotifications(false) }
        withSettings(target) { store, _ ->
            val saved = store.settings.first()
            assertFalse(saved.mirrorMessageNotifications)
            assertTrue(saved.messageNotificationsEnabled)
            assertTrue(saved.showMessagePreviewInNotification)
        }
    }

    @Test
    fun `notification toggles are independent`() = runTest {
        withSettings(file("notifications")) { store, _ ->
            store.setMessageNotificationsEnabled(false)

            val settings = store.settings.first()
            assertFalse(settings.messageNotificationsEnabled)
            assertTrue(
                "Отключение уведомлений о сообщениях не должно глушить задачи",
                settings.taskNotificationsEnabled,
            )
        }
    }

    @Test
    fun `unknown theme value falls back to system`() = runTest {
        withSettings(file("broken")) { store, dataStore ->
            // Имитируем значение, записанное другой версией приложения.
            dataStore.edit { preferences ->
                preferences[stringPreferencesKey("theme_mode")] = "NEON"
            }

            assertEquals(
                "Неизвестное значение не должно ронять приложение",
                ThemeMode.SYSTEM,
                store.settings.first().themeMode,
            )
        }
    }

    @Test
    fun `all toggles round trip across a restart`() = runTest {
        val target = file("all")

        withSettings(target) { store, _ ->
            store.setThemeMode(ThemeMode.LIGHT)
            store.setDynamicColorEnabled(false)
            store.setMessageNotificationsEnabled(false)
            store.setTaskNotificationsEnabled(false)
            store.setShowMessagePreviewInNotification(true)
            store.setSendReadReceipts(false)
            store.setSendTypingIndicator(false)
            store.setAutoDownloadMediaOnWifiOnly(false)
        }

        withSettings(target) { store, _ ->
            assertEquals(
                UserSettings(
                    themeMode = ThemeMode.LIGHT,
                    dynamicColorEnabled = false,
                    messageNotificationsEnabled = false,
                    taskNotificationsEnabled = false,
                    showMessagePreviewInNotification = true,
                    sendReadReceipts = false,
                    sendTypingIndicator = false,
                    autoDownloadMediaOnWifiOnly = false,
                ),
                store.settings.first(),
            )
        }
    }
}
