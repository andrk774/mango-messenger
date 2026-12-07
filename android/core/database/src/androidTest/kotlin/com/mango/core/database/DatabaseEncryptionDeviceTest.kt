package com.mango.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated library-test UID and synthetic files only; never touches installed Mango data. */
@RunWith(AndroidJUnit4::class)
class DatabaseEncryptionDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun name() = "encryption-test-${UUID.randomUUID()}.db"
    private fun fixture(name: String) {
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use {
            it.enableWriteAheadLogging()
            it.execSQL("CREATE TABLE outbox(id INTEGER PRIMARY KEY, payload TEXT NOT NULL)")
            it.execSQL("INSERT INTO outbox VALUES(1,'unsent-secret-fixture')")
            it.execSQL("CREATE VIRTUAL TABLE search USING fts4(text)")
            it.execSQL("INSERT INTO search VALUES('indexed-secret-fixture')")
            it.version = 7
        }
    }
    private fun fail(block: () -> Unit) {
        var rejected = false
        try { block() } catch (_: Exception) { rejected = true }
        assertTrue("Operation must fail without destroying database", rejected)
    }
    private fun verify(name: String, password: ByteArray) {
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, password, null, SQLiteDatabase.OPEN_READONLY, null, null).use {
            assertEquals(7, it.version)
            it.rawQuery("SELECT payload FROM outbox", emptyArray<String>()).use { c -> assertTrue(c.moveToFirst()); assertEquals("unsent-secret-fixture", c.getString(0)) }
            it.rawQuery("SELECT count(*) FROM search WHERE search MATCH 'indexed'", emptyArray<String>()).use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)) }
        }
    }
    @Test fun plaintextOutboxAndSearchMigrateAndReopenEncrypted() {
        val name = name(); fixture(name)
        val key = DatabaseEncryption.prepare(context, name)
        verify(name, key)
        assertFalse(DatabaseEncryption.isPlaintext(context.getDatabasePath(name)))
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            val f = File(context.getDatabasePath(name).path + suffix)
            if (f.exists()) assertFalse(f.readBytes().toString(Charsets.ISO_8859_1).contains("secret-fixture"))
        }
        val reopened = DatabaseEncryption.prepare(context, name)
        assertArrayEquals(key, reopened); verify(name, reopened)
        context.deleteDatabase(name)
    }
    @Test fun interruptedMigrationRetainsOriginalAndCanRetry() {
        val name = name(); fixture(name)
        fail { DatabaseEncryption.prepare(context, name) { error("simulated interruption before atomic replacement") } }
        assertTrue(DatabaseEncryption.isPlaintext(context.getDatabasePath(name)))
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use {
            it.rawQuery("SELECT payload FROM outbox", null).use { c -> assertTrue(c.moveToFirst()); assertEquals("unsent-secret-fixture", c.getString(0)) }
        }
        verify(name, DatabaseEncryption.prepare(context, name))
        context.deleteDatabase(name)
    }
    @Test fun missingOrTamperedKeyFailsWithoutReplacingDatabase() {
        val name = name(); fixture(name)
        DatabaseEncryption.prepare(context, name)
        val database = context.getDatabasePath(name)
        val before = database.readBytes()
        val key = File(context.noBackupFilesDir, "database-keys/$name.key")
        val originalKey = key.readBytes()
        key.writeBytes(originalKey.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
        fail { DatabaseEncryption.prepare(context, name) }
        assertArrayEquals(before, database.readBytes())
        check(key.delete())
        fail { DatabaseEncryption.prepare(context, name) }
        assertFalse(key.exists()); assertArrayEquals(before, database.readBytes())
        key.writeBytes(originalKey)
        verify(name, DatabaseEncryption.prepare(context, name))
        context.deleteDatabase(name)
    }
    @Test fun fullRoomSchemaDraftAndOutboxSurviveEncryption() {
        val name = name()
        val old = Room.databaseBuilder(context, MangoDatabase::class.java, name).build()
        try {
            old.openHelper.writableDatabase.execSQL("INSERT INTO conversations(id,type,title,draft,updated_at,is_favourite) VALUES('chat','GROUP','Existing chat','Unsent draft',1,1)")
        } finally { old.close() }
        val encrypted = Room.databaseBuilder(context, MangoDatabase::class.java, name).openHelperFactory(EncryptedDatabaseFactory(context)).build()
        try {
            encrypted.openHelper.writableDatabase.query("SELECT draft,is_favourite FROM conversations WHERE id='chat'").use { c ->
                assertTrue(c.moveToFirst()); assertEquals("Unsent draft", c.getString(0)); assertEquals(1, c.getInt(1))
            }
        } finally { encrypted.close() }
        assertFalse(DatabaseEncryption.isPlaintext(context.getDatabasePath(name)))
        context.deleteDatabase(name)
    }
}
