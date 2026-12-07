package com.mango.core.data.e2ee

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mango.core.database.e2ee.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Transaction tests; the real cryptography has independent Rust/WASM tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class MlsLocalStoreTest {
    private val json=Json
    private fun args(vararg fields: Pair<String,String>)=buildJsonObject {fields.forEach {(k,v)->put(k,v)}}
    private val engine=MlsEngine { raw ->
        val request=json.parseToJsonElement(raw).jsonObject
        val command=request.getValue("command").jsonPrimitive.content
        val input=request.getValue("args").jsonObject
        if(input["ciphertext"]?.jsonPrimitive?.content=="tampered") "{\"ok\":false,\"error\":\"AUTHENTICATION_FAILED\"}"
        else {
            val prior=request["state"]?.takeUnless {it is JsonNull}?.jsonObject
            val revision=(prior?.get("revision")?.jsonPrimitive?.long ?: 0)+1
            val identity=prior?.get("identity") ?: buildJsonObject {put("account_id",input.getValue("account_id"));put("device_id",input.getValue("device_id"))}
            val output=when(command) {
                "send" -> buildJsonObject {put("ciphertext","encrypted-generation-$revision");put("epoch",1)}
                "receive" -> buildJsonObject {put("kind","message");put("plaintext","private-received")}
                else -> buildJsonObject {put("identity",identity)}
            }
            buildJsonObject {put("ok",true);put("state",buildJsonObject {put("revision",revision);put("identity",identity);put("private_key","local-only")});put("output",output)}.toString()
        }
    }
    private fun database()=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),E2eeDatabase::class.java).build()

    @Test fun epochRetryIsAtomicPreservesLogicalMessageAndRetriesNewWireExactly()=runTest {
        val db=database();var epoch=1L
        val epochEngine=MlsEngine {raw ->
            val request=json.parseToJsonElement(raw).jsonObject
            val command=request.getValue("command").jsonPrimitive.content
            val base=json.parseToJsonElement(engine.transition(raw)).jsonObject
            val output=when(command) {
                "group_info"->buildJsonObject {put("epoch",epoch);put("commit_pending",false)}
                "send"->buildJsonObject {put("epoch",epoch);put("ciphertext","encrypted-$epoch-"+base.getValue("state").jsonObject.getValue("revision"))}
                else->base.getValue("output")
            }
            buildJsonObject {base.forEach {(k,v)->put(k,v)};put("output",output)}.toString()
        }
        try {
            val store=MlsLocalStore(db,epochEngine);store.initialize("alice")
            store.apply("alice","send",args("group_id" to "chat","plaintext" to "local secret"),outboxId="logical")
            val before=db.e2ee().state("alice");val old=store.pending("alice").single();val history=db.e2ee().history("alice","logical")!!
            assertTrue(runCatching {store.rebaseMessage("alice","logical")}.isFailure)
            assertEquals(before,db.e2ee().state("alice"));assertEquals(old,store.pending("alice").single())
            epoch=2
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_rebase BEFORE UPDATE ON e2ee_history BEGIN SELECT RAISE(ABORT,'disk failure'); END")
            assertTrue(runCatching {store.rebaseMessage("alice","logical")}.isFailure)
            assertEquals(before,db.e2ee().state("alice"));assertEquals(old,store.pending("alice").single())
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_rebase")
            val calls=mutableListOf<com.mango.core.network.e2ee.E2eeRelayRequest>()
            val transport=object:MlsRelayTransport {
                override suspend fun deliver(account:String,group:String,body:com.mango.core.network.e2ee.E2eeRelayRequest):com.mango.core.network.e2ee.E2eeReceipt {
                    calls.add(body)
                    if(body.epoch==1L)throw com.mango.core.network.e2ee.E2eeHttpException(409)
                    if(calls.size==2)throw IllegalStateException("lost response")
                    return com.mango.core.network.e2ee.E2eeReceipt(10,2)
                }
                override suspend fun events(account:String,group:String,device:String,after:Long)=com.mango.core.network.e2ee.E2eeDeliveries(emptyList())
            }
            assertTrue(runCatching {MlsRelaySession(store,transport).flush("alice")}.isFailure)
            val fresh=store.pending("alice").single();assertNotEquals(old.wire,fresh.wire);assertEquals(old.operationId,fresh.operationId)
            assertEquals(1,MlsRelaySession(MlsLocalStore(db,epochEngine),transport).flush("alice"))
            assertEquals(calls[1],calls[2]);assertNotEquals(calls[0].operationId,calls[1].operationId)
            assertTrue(store.pending("alice").isEmpty());assertEquals(1,store.history("alice","chat").size)
            val kept=db.e2ee().history("alice","logical")!!
            assertEquals(history.createdAt,kept.createdAt);assertTrue(kept.content.contains("local secret"))
            assertFalse(calls.any {it.toString().contains("local secret")})
        }finally{db.close()}
    }

    @Test fun concurrentSendRetriesCommitOneStateAndOneCiphertext()=runTest {
        val db=database()
        try {
            val first=MlsLocalStore(db,engine);val second=MlsLocalStore(db,engine);first.initialize("alice")
            val request=args("group_id" to "chat","plaintext" to "private-unsent")
            val outputs=listOf(async {first.apply("alice","send",request,outboxId="operation")},async {second.apply("alice","send",request,outboxId="operation")}).awaitAll()
            assertEquals(outputs[0],outputs[1]);assertEquals(2L,db.e2ee().state("alice")!!.revision)
            assertEquals(1,db.e2ee().pending("alice").size)
            assertFalse(db.e2ee().pending("alice","operation")!!.wire.contains("private-unsent"))
            assertTrue(db.e2ee().history("alice","operation")!!.content.contains("private-unsent"))
            assertNull(db.e2ee().state("bob"));assertNull(db.e2ee().history("bob","operation"))
            first.acknowledgeMessage("alice","operation")
            assertNotNull(db.e2ee().history("alice","operation"));assertNull(db.e2ee().pending("alice","operation"))
            assertEquals(outputs[0],first.apply("alice","send",request,outboxId="operation"))
            assertEquals(2L,db.e2ee().state("alice")!!.revision);assertNull(db.e2ee().pending("alice","operation"))
        } finally {db.close()}
    }
    @Test fun persistenceFailureRollsBackRatchetAndOutbox()=runTest {
        val db=database()
        try {
            val store=MlsLocalStore(db,engine);store.initialize("alice")
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_history BEFORE INSERT ON e2ee_history BEGIN SELECT RAISE(ABORT,'simulated storage failure'); END")
            val result=runCatching {store.apply("alice","send",args("group_id" to "chat","plaintext" to "private"),outboxId="failed")}
            assertTrue(result.isFailure);assertEquals(1L,db.e2ee().state("alice")!!.revision)
            assertNull(db.e2ee().pending("alice","failed"));assertNull(db.e2ee().history("alice","failed"))
        } finally {db.close()}
    }
    @Test fun replayReturnsSavedHistoryAndFailureDoesNotConsumeReceivingState()=runTest {
        val db=database()
        try {
            val store=MlsLocalStore(db,engine);store.initialize("alice")
            val input=args("group_id" to "chat","ciphertext" to "authentic")
            val output=store.apply("alice","receive",input,inboxId="event")
            assertEquals(output,MlsLocalStore(db,engine).apply("alice","receive",input,inboxId="event"))
            assertEquals(2L,db.e2ee().state("alice")!!.revision)
            assertTrue(runCatching {store.apply("alice","receive",args("group_id" to "chat","ciphertext" to "tampered"),inboxId="bad")}.isFailure)
            assertTrue(runCatching {store.apply("alice","receive",args("group_id" to "chat","ciphertext" to "different"),inboxId="event")}.isFailure)
            assertEquals(2L,db.e2ee().state("alice")!!.revision);assertNull(db.e2ee().received("alice","bad"))
        } finally {db.close()}
    }
    @Test fun fileReopenPreservesPendingCiphertextHistoryAndIdentity()=runTest {
        val context=ApplicationProvider.getApplicationContext<Context>();val name="e2ee-transaction-test.db";context.deleteDatabase(name)
        fun open()=Room.databaseBuilder(context,E2eeDatabase::class.java,name).build()
        var db=open()
        try {
            val store=MlsLocalStore(db,engine);val identity=store.initialize("alice")
            val input=args("group_id" to "chat","plaintext" to "not-yet-sent")
            val wire=store.apply("alice","send",input,outboxId="persistent")
            db.close();db=open()
            val reopened=MlsLocalStore(db,engine);assertEquals(identity,reopened.initialize("alice"))
            assertEquals(wire,reopened.apply("alice","send",input,outboxId="persistent"))
            assertNotNull(db.e2ee().history("alice","persistent"))
        } finally {db.close();context.deleteDatabase(name)}
    }

    @Test fun cursorFailureRollsBackReceivedHistoryAndRatchet()=runTest {
        val db=database()
        try {
            val store=MlsLocalStore(db,engine);store.initialize("alice")
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_cursor BEFORE INSERT ON e2ee_cursor BEGIN SELECT RAISE(ABORT,'simulated cursor failure'); END")
            val input=args("group_id" to "chat","ciphertext" to "authentic")
            assertTrue(runCatching {store.apply("alice","receive",input,inboxId="event",sequence=9,expectedKind="message")}.isFailure)
            assertEquals(1L,db.e2ee().state("alice")!!.revision)
            assertNull(db.e2ee().history("alice","event"));assertNull(db.e2ee().received("alice","event"));assertEquals(0L,store.cursor("alice","chat"))
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_cursor")
            store.apply("alice","receive",input,inboxId="event",sequence=9,expectedKind="message")
            assertEquals(9L,store.cursor("alice","chat"));assertEquals(2L,db.e2ee().state("alice")!!.revision)
            store.apply("alice","receive",input,inboxId="event",sequence=9,expectedKind="message")
            assertEquals(2L,db.e2ee().state("alice")!!.revision)
            assertTrue(runCatching {store.apply("alice","receive",input,inboxId="event",sequence=10,expectedKind="message")}.isFailure)
            assertTrue(runCatching {store.apply("alice","receive",input,inboxId="event",sequence=9,expectedKind="commit")}.isFailure)
            assertTrue(runCatching {store.apply("alice","receive",input,inboxId="another",sequence=8,expectedKind="message")}.isFailure)
            assertEquals(9L,store.cursor("alice","chat"));assertEquals(2L,db.e2ee().state("alice")!!.revision)
        } finally {db.close()}
    }

    @Test fun relayRetryUsesPersistedBytesAndDoesNotSkipPeerEvents()=runTest {
        val db=database()
        try {
            val store=MlsLocalStore(db,engine);store.initialize("alice")
            store.apply("alice","send",args("group_id" to "chat","plaintext" to "private-unsent"),outboxId="operation")
            val calls=mutableListOf<com.mango.core.network.e2ee.E2eeRelayRequest>()
            val transport=object : MlsRelayTransport {
                override suspend fun deliver(account:String,group:String,body:com.mango.core.network.e2ee.E2eeRelayRequest):com.mango.core.network.e2ee.E2eeReceipt {
                    assertEquals("alice",account);assertEquals("chat",group);calls.add(body)
                    if(calls.size==1) throw java.io.IOException("response lost after acceptance")
                    return com.mango.core.network.e2ee.E2eeReceipt(50,1)
                }
                override suspend fun events(account:String,group:String,device:String,after:Long)=com.mango.core.network.e2ee.E2eeDeliveries(emptyList())
            }
            assertTrue(runCatching {MlsRelaySession(store,transport).flush("alice")}.isFailure)
            assertEquals(1,store.pending("alice").size)
            assertEquals(1,MlsRelaySession(MlsLocalStore(db,engine),transport).flush("alice"))
            assertEquals(calls[0],calls[1]);assertFalse(calls[0].toString().contains("private-unsent"))
            assertTrue(store.pending("alice").isEmpty());assertEquals(0L,store.cursor("alice","chat"))
            assertNotNull(db.e2ee().history("alice","operation"))
        } finally {db.close()}
    }

    @Test fun invalidReceiptAndInvalidPageKeepDurableState()=runTest {
        val db=database()
        try {
            val store=MlsLocalStore(db,engine);store.initialize("alice")
            store.apply("alice","send",args("group_id" to "chat","plaintext" to "private-unsent"),outboxId="operation")
            val transport=object : MlsRelayTransport {
                override suspend fun deliver(account:String,group:String,body:com.mango.core.network.e2ee.E2eeRelayRequest)=com.mango.core.network.e2ee.E2eeReceipt(50,99)
                override suspend fun events(account:String,group:String,device:String,after:Long)=com.mango.core.network.e2ee.E2eeDeliveries(listOf(
                    com.mango.core.network.e2ee.E2eeDelivery("later",3,"MESSAGE","authentic"),
                    com.mango.core.network.e2ee.E2eeDelivery("earlier",2,"MESSAGE","authentic")))
            }
            val session=MlsRelaySession(store,transport)
            assertTrue(runCatching {session.flush("alice")}.isFailure)
            assertEquals(1,store.pending("alice").size)
            val revision=db.e2ee().state("alice")!!.revision
            assertTrue(runCatching {session.pull("alice","chat")}.isFailure)
            assertEquals(revision,db.e2ee().state("alice")!!.revision);assertEquals(0L,store.cursor("alice","chat"))
            assertNull(db.e2ee().history("alice","later"))
        } finally {db.close()}
    }

    @Test fun migrationKeepsOldVaultAndQueueWithoutDestructiveFallback()=runTest {
        val context=ApplicationProvider.getApplicationContext<Context>();val name="e2ee-v1-migration-test.db";context.deleteDatabase(name)
        val file=context.getDatabasePath(name);file.parentFile!!.mkdirs()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file,null).use { legacy ->
            legacy.execSQL("CREATE TABLE e2ee_state (accountId TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL, privateState TEXT NOT NULL)")
            legacy.execSQL("CREATE TABLE e2ee_outbox (accountId TEXT NOT NULL, operationId TEXT NOT NULL, groupId TEXT NOT NULL, command TEXT NOT NULL, wire TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(accountId,operationId))")
            legacy.execSQL("CREATE TABLE e2ee_inbox (accountId TEXT NOT NULL, eventId TEXT NOT NULL, wireHash TEXT NOT NULL, PRIMARY KEY(accountId,eventId))")
            legacy.execSQL("CREATE TABLE e2ee_history (accountId TEXT NOT NULL, messageId TEXT NOT NULL, groupId TEXT NOT NULL, content TEXT NOT NULL, outgoing INTEGER NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(accountId,messageId))")
            legacy.execSQL("INSERT INTO e2ee_state VALUES('alice',10,'private-state-preserved')")
            legacy.execSQL("INSERT INTO e2ee_outbox VALUES('alice','first','chat','send','wire-first',100)")
            legacy.execSQL("INSERT INTO e2ee_outbox VALUES('alice','second','chat','send','wire-second',50)")
            legacy.version=1
        }
        val db=Room.databaseBuilder(context,E2eeDatabase::class.java,name).addMigrations(E2eeDatabase.MIGRATION_1_2, E2eeDatabase.MIGRATION_2_3, E2eeDatabase.MIGRATION_3_4).build()
        try {
            assertEquals("private-state-preserved",db.e2ee().state("alice")!!.privateState)
            assertEquals(listOf("first","second"),db.e2ee().pending("alice").map {it.operationId})
            assertEquals(listOf("wire-first","wire-second"),db.e2ee().pending("alice").map {it.wire})
            db.e2ee().cursor(E2eeCursor("alice","chat",7));assertEquals(7L,db.e2ee().cursor("alice","chat"))
        } finally {db.close();context.deleteDatabase(name)}
    }
}
