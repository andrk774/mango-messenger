package com.mango.core.data.e2ee

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mango.core.database.EncryptedDatabaseFactory
import com.mango.core.database.e2ee.E2eeDatabase
import com.mango.core.network.e2ee.E2eeLegacySnapshot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Physical ARM64 JNI + persistent SQLCipher. No real accounts or photos. */
@RunWith(AndroidJUnit4::class)
class LegacyHistoryDeviceTest {
    @Test fun verifiedLegacyFilesSurviveRestartAndOfflineArchiveRestore()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="legacy-test-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,E2eeDatabase::class.java,name).openHelperFactory(EncryptedDatabaseFactory(context)).build()
        var db=open()
        try {
            val bytes="Synthetic legacy file".toByteArray()
            fun snapshot(body:String="Synthetic edited text"):E2eeLegacySnapshot {
                val content=buildJsonObject {
                    put("version",1);put("accountId","alice");put("groupId","chat")
                    put("attachmentHashes",buildJsonObject {put("file",EncryptedEnvelope.digest(bytes))})
                    put("messages",buildJsonArray {add(buildJsonObject {
                        put("id","old");put("conversationId","chat");put("senderId","bob");put("seq",1);put("type","FILE")
                        put("createdAt","2026-12-05T00:00:00Z");put("body",body);put("editedAt","2026-12-05T00:00:01Z")
                        put("replyTo",buildJsonObject {put("messageId","previous")})
                        put("attachments",buildJsonArray {add(buildJsonObject {put("id","file");put("fileName","test.txt");put("mimeType","text/plain");put("sizeBytes",bytes.size)})})
                    })})
                }.toString()
                return E2eeLegacySnapshot(content,EncryptedEnvelope.digest(content.toByteArray()),1,1)
            }
            val source=snapshot();var store=MlsLocalStore(db);store.initialize("alice")
            val identity=store.existingIdentity("alice")
            val migration=LegacyHistory(store)
            assertTrue(runCatching {migration.migrate("alice","chat",{source}){_,_->bytes.copyOf().also {it[0]=0}}}.isFailure)
            assertNull(store.recoverySnapshot("alice"))
            var reads=0
            assertTrue(runCatching {migration.migrate("alice","chat",{if(++reads==1)source else snapshot("Changed")}){_,_->bytes.copyOf()}}.isFailure)
            assertNull(store.recoverySnapshot("alice"))
            val result=migration.migrate("alice","chat",{source}){_,_->bytes.copyOf()}
            assertEquals(1,result.files);assertEquals(1,result.messages)
            assertEquals(identity,store.existingIdentity("alice"))
            db.close();db=open();store=MlsLocalStore(db)
            assertTrue(LegacyHistory(store).migrate("alice","chat",{source}){_,_->error("Retry must use saved file")}.alreadyImported)
            assertArrayEquals(bytes,EncryptedHistory(store).attachment("alice","chat","file"))
            assertTrue(EncryptedHistory(store).messages("alice").single().fromLegacy)
            val archive=EncryptedHistory(store).export("alice"){_,_->error("Archive must be self-contained")}
            val prior=store.recoverySnapshot("alice")
            assertTrue(runCatching {EncryptedHistory(store).restore("bob",archive.archive,archive.key)}.isFailure)
            assertEquals(prior,store.recoverySnapshot("alice"));assertNull(store.recoverySnapshot("bob"))
            assertEquals(1,EncryptedHistory(store).restore("alice",archive.archive,archive.key))
            assertEquals(identity,store.existingIdentity("alice"))
        }finally {
            db.close();context.deleteDatabase(name)
            for(suffix in listOf(".key",".key.bak",".key.new",".lock"))java.io.File(context.noBackupFilesDir,"database-keys/$name$suffix").delete()
        }
    }
}
