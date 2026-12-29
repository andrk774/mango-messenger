package com.mango.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class FavouritesMigrationTest {
    @Test fun upgradePreservesDraftAndValidatesFullRoomSchema() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "favourites-migration-test.db"
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/com.mango.core.database.MangoDatabase/1.json").readText()).getJSONObject("database")
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
                val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
                for (j in 0 until indices.length()) old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
            }
            old.execSQL("INSERT INTO conversations(id,type,title,draft,updated_at) VALUES('chat','GROUP','Existing chat','Unsent draft',1)")
            old.execSQL("INSERT INTO messages(id,conversation_id,sender_id,client_msg_id,seq,type,body,delivery_status,sync_status,created_at) VALUES('old','chat','alice','old',1,'TEXT','Existing message','SENT','SYNCED',1)")
            old.version = 1
        }
        val db = Room.databaseBuilder(context, MangoDatabase::class.java, name).addMigrations(MangoDatabase.MIGRATION_1_2, MangoDatabase.MIGRATION_2_3, MangoDatabase.MIGRATION_3_4, MangoDatabase.MIGRATION_4_5, MangoDatabase.MIGRATION_5_6, MangoDatabase.MIGRATION_6_7).build()
        try {
            val chat = db.conversationDao().findById("chat")!!
            assertEquals("Unsent draft", chat.draft)
            assertFalse(chat.isFavourite)
            assertFalse(chat.returnLater)
            assertFalse(chat.isPinned)
            assertFalse(chat.isArchived)
            assertEquals("Existing message",db.messageDao().findById("old")!!.body)
            assertNull(db.messageDao().findById("old")!!.historyOrigin)
            db.conversationDao().upsertFromServer(chat.copy(isFavourite = true, draft = null))
            assertTrue(db.conversationDao().findById("chat")!!.isFavourite)
            db.conversationDao().advanceLastReadSeq("chat", 1L)
            val baseline = db.conversationDao().findById("chat")!!
            db.conversationDao().setReturnLater("chat", true)
            assertEquals(baseline.copy(returnLater = true), db.conversationDao().findById("chat"))
            db.conversationDao().setReturnLater("chat", false)
            assertEquals(baseline, db.conversationDao().findById("chat"))
            db.conversationDao().setOrganization("chat", pinned = true, archived = false)
            assertEquals(baseline.copy(isPinned = true), db.conversationDao().findById("chat"))
            db.conversationDao().upsertFromServer(baseline.copy(isArchived = true, draft = null))
            assertEquals(baseline.copy(isArchived = true), db.conversationDao().findById("chat"))
            val snapshot = com.mango.core.database.entity.ChatFolderCache("owner", "[]")
            db.conversationDao().saveFolderCache(snapshot)
            assertEquals("[]", db.conversationDao().folderCache("owner"))
            assertNull(db.conversationDao().folderCache("other"))
            assertEquals("Unsent draft", db.conversationDao().findById("chat")!!.draft)
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
