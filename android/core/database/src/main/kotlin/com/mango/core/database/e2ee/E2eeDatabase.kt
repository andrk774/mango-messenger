package com.mango.core.database.e2ee

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mango.core.database.EncryptedDatabaseFactory

@Entity(tableName = "e2ee_state")
data class E2eeState(@PrimaryKey val accountId: String, val revision: Long, val privateState: String)

@Entity(tableName = "e2ee_outbox", primaryKeys = ["accountId", "operationId"])
data class E2eeOutbox(val accountId: String, val operationId: String, val groupId: String,
    val command: String, val wire: String, val createdAt: Long, @ColumnInfo(defaultValue = "0") val revision: Long = 0)

@Entity(tableName = "e2ee_inbox", primaryKeys = ["accountId", "eventId"],
    indices = [Index(value = ["accountId", "groupId", "sequence"], unique = true)])
data class E2eeInbox(val accountId: String, val eventId: String, val wireHash: String,
    val groupId: String? = null, val sequence: Long? = null)

@Entity(tableName = "e2ee_cursor", primaryKeys = ["accountId", "groupId"])
data class E2eeCursor(val accountId: String, val groupId: String, val sequence: Long)

@Entity(tableName = "e2ee_settings", primaryKeys = ["accountId", "name"])
data class E2eeSetting(val accountId: String, val name: String, val value: String)

@Entity(tableName = "e2ee_uploads", primaryKeys = ["accountId", "operationId"])
data class E2eeUpload(val accountId: String, val operationId: String, val groupId: String, val content: String, val createdAt: Long)

/** Excludes the potentially 11 MiB ciphertext plan from a CursorWindow row. */
data class E2eeUploadHeader(val accountId:String,val operationId:String,val groupId:String,val createdAt:Long,val contentBytes:Int)

@Entity(tableName = "e2ee_history", primaryKeys = ["accountId", "messageId"])
data class E2eeHistory(val accountId: String, val messageId: String, val groupId: String,
    val content: String, val outgoing: Boolean, val createdAt: Long)

@Dao
interface E2eeDao {
    @Query("SELECT accountId,operationId,groupId,createdAt,length(CAST(content AS BLOB)) AS contentBytes FROM e2ee_uploads WHERE accountId=:account ORDER BY createdAt,operationId") suspend fun uploadHeaders(account:String):List<E2eeUploadHeader>
    @Query("SELECT substr(CAST(content AS BLOB),:offset,:size) FROM e2ee_uploads WHERE accountId=:account AND operationId=:id") suspend fun uploadChunk(account:String,id:String,offset:Int,size:Int):ByteArray?
    @Insert suspend fun upload(value: E2eeUpload)
    @Query("DELETE FROM e2ee_uploads WHERE accountId=:account AND operationId=:id") suspend fun finishUpload(account: String, id: String)
    @Query("SELECT * FROM e2ee_history WHERE accountId=:account ORDER BY createdAt, messageId") suspend fun allHistory(account: String): List<E2eeHistory>
    @Query("SELECT * FROM e2ee_state WHERE accountId=:account") suspend fun state(account: String): E2eeState?
    @Upsert suspend fun state(value: E2eeState)
    @Query("SELECT * FROM e2ee_outbox WHERE accountId=:account AND operationId=:id") suspend fun pending(account: String, id: String): E2eeOutbox?
    @Query("SELECT * FROM e2ee_outbox WHERE accountId=:account ORDER BY revision, createdAt, operationId") suspend fun pending(account: String): List<E2eeOutbox>
    @Insert suspend fun enqueue(value: E2eeOutbox)
    @Update suspend fun replacePending(value: E2eeOutbox): Int
    @Query("DELETE FROM e2ee_outbox WHERE accountId=:account AND operationId=:id") suspend fun acknowledge(account: String, id: String)
    @Query("SELECT * FROM e2ee_inbox WHERE accountId=:account AND eventId=:id") suspend fun received(account: String, id: String): E2eeInbox?
    @Insert suspend fun received(value: E2eeInbox)
    @Query("SELECT * FROM e2ee_history WHERE accountId=:account AND messageId=:id") suspend fun history(account: String, id: String): E2eeHistory?
    @Query("SELECT * FROM e2ee_history WHERE accountId=:account AND groupId=:group ORDER BY createdAt, messageId") suspend fun historyForGroup(account: String, group: String): List<E2eeHistory>
    @Insert suspend fun history(value: E2eeHistory)
    @Update suspend fun replaceHistory(value: E2eeHistory): Int
    @Query("SELECT sequence FROM e2ee_cursor WHERE accountId=:account AND groupId=:group") suspend fun cursor(account: String, group: String): Long?
    @Upsert suspend fun cursor(value: E2eeCursor)
    @Query("SELECT value FROM e2ee_settings WHERE accountId=:account AND name=:name") suspend fun setting(account: String, name: String): String?
    @Upsert suspend fun setting(value: E2eeSetting)
    @Query("SELECT name FROM e2ee_settings WHERE accountId=:account AND substr(name,1,length(:prefix))=:prefix") suspend fun settingNames(account:String,prefix:String):List<String>
    @Query("DELETE FROM e2ee_settings WHERE accountId=:account AND substr(name,1,length(:prefix))=:prefix") suspend fun deleteSettingsPrefix(account:String,prefix:String)
    @Query("DELETE FROM e2ee_settings WHERE accountId=:account AND name LIKE 'readonly-recovery-part-%'") suspend fun deleteRecoveryParts(account:String)
}

/** Separate from the disposable login cache: signing out must not reset an MLS ratchet.
 * SQLCipher encrypts state, history, indexes, outgoing queue and WAL. Android backup is disabled.
 * Deleting this vault requires device revocation/recovery, not ordinary cache clearing.
 */
@Database(entities = [E2eeState::class, E2eeOutbox::class, E2eeInbox::class, E2eeHistory::class, E2eeCursor::class, E2eeSetting::class, E2eeUpload::class], version = 4, exportSchema = true)
abstract class E2eeDatabase : RoomDatabase() {
    abstract fun e2ee(): E2eeDao
    companion object {
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE e2ee_uploads (accountId TEXT NOT NULL, operationId TEXT NOT NULL, groupId TEXT NOT NULL, content TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(accountId,operationId))")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE e2ee_settings (accountId TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(accountId,name))")
            }
        }
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE e2ee_outbox ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
                // Existing unpublished foundation queues used insertion order, not wall-clock order.
                db.execSQL("UPDATE e2ee_outbox SET revision=rowid")
                db.execSQL("ALTER TABLE e2ee_inbox ADD COLUMN groupId TEXT")
                db.execSQL("ALTER TABLE e2ee_inbox ADD COLUMN sequence INTEGER")
                db.execSQL("CREATE UNIQUE INDEX index_e2ee_inbox_accountId_groupId_sequence ON e2ee_inbox(accountId,groupId,sequence)")
                db.execSQL("CREATE TABLE e2ee_cursor (accountId TEXT NOT NULL, groupId TEXT NOT NULL, sequence INTEGER NOT NULL, PRIMARY KEY(accountId,groupId))")
            }
        }
        fun open(context: Context): E2eeDatabase = Room.databaseBuilder(context, E2eeDatabase::class.java, "mango-e2ee.db")
            .openHelperFactory(EncryptedDatabaseFactory(context))
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
            .build()
    }
}
