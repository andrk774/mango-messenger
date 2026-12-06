package com.mango.core.data.e2ee

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mango.core.database.MangoDatabase
import com.mango.core.database.e2ee.*
import com.mango.core.database.entity.*
import com.mango.core.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Chat projection tests use real Room transactions; crypto is checked separately with JNI/WASM. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
class EncryptedHistoryProjectionTest {
    private val identity=buildJsonObject {put("account_id","alice");put("device_id","device")}
    private fun record(id:String,legacy:Boolean=false,file:Boolean=false,deleted:Boolean=false):JsonObject {
        val message=buildJsonObject {
            put("version",1);put("id",id);put("kind",if(file)"media" else "text")
            put("body",if(deleted)"Сообщение удалено" else "Preserved text");put("createdAt","2026-12-05T00:00:00Z");put("replyToId",JsonNull)
            if(file)put("attachments",buildJsonArray {add(buildJsonObject {
                put("id","file");put("fileName","test.txt");put("mimeType","text/plain");put("sizeBytes",3)
                put("contentHash","a".repeat(64));put("cipherHash","b".repeat(64))
                put("key",EncryptedEnvelope.encode(ByteArray(32)));put("nonce",EncryptedEnvelope.encode(ByteArray(12)))
            })})
        }
        val content=buildJsonObject {
            put("kind","message");put("sender",identity);put("plaintext",EncryptedEnvelope.encode(message.toString().toByteArray()))
            if(legacy) {
                put("origin","legacy-import")
                put("legacy",buildJsonObject {
                    put("seq",if(deleted)2 else 1);put("editedAt","2026-12-05T00:00:01Z")
                    if(deleted)put("deletedAt","2026-12-05T00:00:02Z")
                    put("replyTo",buildJsonObject {put("messageId","prior");put("senderName","Bob");put("textSnapshot","Earlier text")})
                })
            }
        }
        return buildJsonObject {put("id",id);put("group_id","chat");put("content",content.toString())}
    }
    private suspend fun withDatabases(block:suspend (MangoDatabase,E2eeDatabase,MlsLocalStore)->Unit) {
        val main=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),MangoDatabase::class.java).build()
        val vault=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),E2eeDatabase::class.java).build()
        try {
            main.userDao().upsert(UserEntity("alice","alice","Alice",null,null,PresenceStatus.OFFLINE,null,true,1))
            main.conversationDao().upsertFromServer(ConversationEntity("chat",ConversationType.GROUP,"Chat",null,mutedUntil=null,draft="Unsent",myRole=MemberRole.OWNER,leftAt=null,updatedAt=1))
            vault.e2ee().state(E2eeState("alice",1,buildJsonObject {put("identity",identity);put("groups",buildJsonArray {})}.toString()))
            block(main,vault,MlsLocalStore(vault,MlsEngine {error("Projection must not use or modify sending keys")}))
        }finally{main.close();vault.close()}
    }
    @Test fun migratedHistoryIsVisibleWithMetadataAndTombstonesWithoutDuplicateRows()=runTest {
        withDatabases {main,_,store->
            store.saveRecoverySnapshot("alice",buildJsonObject {put("records",JsonArray(listOf(record("old",legacy=true,file=true),record("deleted",legacy=true,deleted=true))));put("blobs",buildJsonArray {})})
            val projection=EncryptedHistoryProjection(store,main)
            projection.project("alice","chat");projection.project("alice","chat")
            val messages=main.messageDao().observeRecent("chat").first()
            assertEquals(2,messages.size)
            val old=messages.single {it.id=="old"}
            assertEquals("legacy",old.historyOrigin);assertEquals("Preserved text",old.body)
            assertEquals("prior",old.replyToId);assertEquals("Bob",old.replyToSenderName);assertNotNull(old.editedAt)
            assertNotNull(messages.single {it.id=="deleted"}.deletedAt)
            assertEquals("e2ee-archive-file",main.attachmentDao().forMessages(listOf("old")).single().id)
            assertTrue(main.conversationDao().findById("chat")!!.e2eeRequired)
            assertEquals("Unsent",main.conversationDao().findById("chat")!!.draft)
        }
    }
    @Test fun authenticatedLiveEventReplacesReadingCopyAndItsAttachmentExactlyOnce()=runTest {
        withDatabases {main,vault,store->
            val row=record("message",file=true)
            store.saveRecoverySnapshot("alice",buildJsonObject {put("records",JsonArray(listOf(row)));put("blobs",buildJsonArray {})})
            val projection=EncryptedHistoryProjection(store,main)
            projection.project("alice","chat")
            assertEquals("recovery",main.messageDao().findById("e2ee-device-message")!!.historyOrigin)
            vault.e2ee().history(E2eeHistory("alice","server-event","chat",row.getValue("content").jsonPrimitive.content,false,1796428800000))
            projection.project("alice","chat");projection.project("alice","chat")
            assertEquals(1,main.messageDao().observeRecent("chat").first().size)
            assertNull(main.messageDao().findById("e2ee-device-message")!!.historyOrigin)
            assertEquals(listOf("e2ee-file"),main.attachmentDao().forMessages(listOf("e2ee-device-message")).map {it.id})
        }
    }
    @Test fun accountSwitchCannotProjectPreviousOwnersArchiveIntoNewAccount()=runTest {
        withDatabases {main,_,store->
            store.saveRecoverySnapshot("alice",buildJsonObject {put("records",JsonArray(listOf(record("old",legacy=true))));put("blobs",buildJsonArray {})})
            main.userDao().clearCurrentUserFlag()
            EncryptedHistoryProjection(store,main).project("alice","chat")
            assertTrue(main.messageDao().observeRecent("chat").first().isEmpty())
        }
    }
}
