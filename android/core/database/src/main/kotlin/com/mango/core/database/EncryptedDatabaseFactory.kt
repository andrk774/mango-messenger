package com.mango.core.database

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.mango.core.security.LocalStorageCipher
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.SecureRandom
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** Encrypts the entire Room database, including outbox, indexes and WAL.
 * Migration runs on first database access, before Room opens any connection.
 * This is device storage encryption, not transport/E2E encryption.
 */
class EncryptedDatabaseFactory(private val context: Context) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val name = requireNotNull(configuration.name)
        require(!configuration.useNoBackupDirectory)
        return object : SupportSQLiteOpenHelper {
            private var wal = false
            private val helper = lazy {
                val password = DatabaseEncryption.prepare(context, name)
                val callback = configuration.callback
                // Never let a wrong/lost key trigger SQLite's default file deletion.
                val guarded = object : SupportSQLiteOpenHelper.Callback(callback.version) {
                    override fun onCreate(db: SupportSQLiteDatabase) = callback.onCreate(db)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = callback.onUpgrade(db, oldVersion, newVersion)
                    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = callback.onDowngrade(db, oldVersion, newVersion)
                    override fun onConfigure(db: SupportSQLiteDatabase) = callback.onConfigure(db)
                    override fun onOpen(db: SupportSQLiteDatabase) = callback.onOpen(db)
                    override fun onCorruption(db: SupportSQLiteDatabase) { error("Local database cannot be read; data preserved for recovery") }
                }
                SupportOpenHelperFactory(password).create(
                    SupportSQLiteOpenHelper.Configuration.builder(configuration.context).name(name).callback(guarded).build(),
                ).also { it.setWriteAheadLoggingEnabled(wal) }
            }
            override val databaseName: String = name
            override val writableDatabase: SupportSQLiteDatabase get() = helper.value.writableDatabase
            override val readableDatabase: SupportSQLiteDatabase get() = helper.value.readableDatabase
            override fun setWriteAheadLoggingEnabled(enabled: Boolean) { wal = enabled; if (helper.isInitialized()) helper.value.setWriteAheadLoggingEnabled(enabled) }
            override fun close() { if (helper.isInitialized()) helper.value.close() }
        }
    }
}

internal object DatabaseEncryption {
    private val lock = Any()
    private val header = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    private val preserveOnError = DatabaseErrorHandler { _, _ -> error("Local database is unreadable; existing files preserved") }

    fun isPlaintext(file: File): Boolean = file.isFile && file.length() >= header.size &&
        FileInputStream(file).use { input -> ByteArray(header.size).also { input.read(it) }.contentEquals(header) }

    fun prepare(context: Context, name: String, beforeReplace: () -> Unit = {}): ByteArray = synchronized(lock) {
        require(name.matches(Regex("[A-Za-z0-9_.-]+")) && name != "." && name != "..")
        System.loadLibrary("sqlcipher")
        val folder = File(context.noBackupFilesDir, "database-keys").apply { check(mkdirs() || isDirectory) }
        RandomAccessFile(File(folder, "$name.lock"), "rw").use { stream ->
            stream.channel.lock().use {
                val database = context.getDatabasePath(name)
                check(database.parentFile!!.mkdirs() || database.parentFile!!.isDirectory)
                val keyFile = AtomicFile(File(folder, "$name.key"))
                val cipher = LocalStorageCipher("mango_database_key_v1")
                val binding = ("mango-room:" + name).toByteArray()
                val raw = if (keyFile.baseFile.exists() || File(keyFile.baseFile.path + ".bak").exists()) {
                    cipher.decrypt(keyFile.openRead().use { it.readBytes() }, binding)
                } else {
                    check(!database.exists() || database.length() == 0L || isPlaintext(database)) { "Database key missing; data preserved for recovery" }
                    SecureRandom().generateSeed(32).also { key ->
                        val encrypted = cipher.encrypt(key, binding)
                        val output = keyFile.startWrite()
                        try { output.write(encrypted); keyFile.finishWrite(output) }
                        catch (failure: Throwable) { keyFile.failWrite(output); key.fill(0); throw failure }
                    }
                }
                check(raw.size == 32) { "Invalid database key; recovery required" }
                val password = raw.joinToString("") { "%02x".format(it.toInt() and 255) }.toByteArray(Charsets.US_ASCII)
                raw.fill(0)
                try {
                    if (isPlaintext(database)) migrate(database, password, beforeReplace)
                    password
                } catch (failure: Throwable) { password.fill(0); throw failure }
            }
        }
    }

    private fun migrate(original: File, password: ByteArray, beforeReplace: () -> Unit) {
        val temporary = File(original.parentFile, original.name + ".encrypting")
        // Only this transaction's scratch file is disposable; original is retained
        // until a complete, independently verified encrypted copy is durable.
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            val file = File(temporary.path + suffix)
            check(!file.exists() || file.delete()) { "Cannot remove incomplete encryption scratch file" }
        }
        var expectedVersion = 0
        var expectedCounts: Map<String, Long> = emptyMap()
        // SQLite applies the connection's CREATE flag to attached databases too.
        SQLiteDatabase.openDatabase(original.path, "", null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, preserveOnError, null).use { source ->
            source.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", emptyArray<String>()).use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 0) { "Database busy; migration deferred" }
            }
            source.rawQuery("PRAGMA journal_mode=DELETE", emptyArray<String>()).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0).equals("delete", true))
            }
            expectedVersion = source.version
            expectedCounts = tableCounts(source)
            source.execSQL("ATTACH DATABASE ? AS encrypted KEY ?", arrayOf(temporary.path, String(password, Charsets.US_ASCII)))
            try {
                source.rawQuery("SELECT sqlcipher_export('encrypted')", emptyArray<String>()).use { check(it.moveToFirst()) }
                source.execSQL("PRAGMA encrypted.user_version=$expectedVersion")
            } finally { source.execSQL("DETACH DATABASE encrypted") }
        }
        SQLiteDatabase.openDatabase(temporary.path, password, null, SQLiteDatabase.OPEN_READWRITE, preserveOnError, null).use { target ->
            target.rawQuery("PRAGMA integrity_check", emptyArray<String>()).use { check(it.moveToFirst() && it.getString(0) == "ok") }
            check(target.version == expectedVersion && tableCounts(target) == expectedCounts) { "Encrypted copy verification failed" }
        }
        check(!isPlaintext(temporary))
        RandomAccessFile(temporary, "rw").use { it.fd.sync() }
        beforeReplace()
        Os.rename(temporary.path, original.path)
        val directory = Os.open(original.parentFile!!.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(directory) } finally { Os.close(directory) }
    }

    private fun tableCounts(database: SQLiteDatabase): Map<String, Long> {
        val names = mutableListOf<String>()
        database.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", emptyArray<String>()).use {
            while (it.moveToNext()) names += it.getString(0)
        }
        return names.associateWith { name ->
            database.rawQuery("SELECT count(*) FROM \"" + name.replace("\"", "\"\"") + "\"", emptyArray<String>()).use { check(it.moveToFirst()); it.getLong(0) }
        }
    }
}
