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

@RunWith(AndroidJUnit4::class)
class LegacyPagesDeviceTest {
    @Test fun largeHistoryResumesWithSharedFileAcrossPages()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>();val name="legacy-pages-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,E2eeDatabase::class.java,name).openHelperFactory(EncryptedDatabaseFactory(context)).build()
        var db=open()
        try {
            val file="one synthetic file reused on two pages".toByteArray();val hash=EncryptedEnvelope.digest(file)
            var failAfter=100L;var downloads=0;val requests=mutableListOf<Long>();val total=1250
            val body="Synthetic secret history "+"x".repeat(7000)
            assertTrue(total.toLong()*body.toByteArray().size>8L*1024*1024)
            suspend fun fetch(after:Long,revision:String?):E2eeLegacySnapshot {
                requests+=after;require(revision==null||revision=="1")
                if(after==failAfter){failAfter=-1;error("synthetic connection loss")}
                val end=minOf(total.toLong(),after+100);val count=(end-after).toInt()
                val hasFile=(after until end).any {it==0L||it==100L}
                val text=buildJsonObject {
                    put("version",2);put("accountId","alice");put("groupId","chat");put("revision","1");put("afterSeq",after);put("nextSeq",end);put("total",total);put("complete",end==total.toLong())
                    put("messages",buildJsonArray {for(i in after until end)add(buildJsonObject {
                        put("id","message-$i");put("conversationId","chat");put("senderId","bob");put("seq",i+1);put("createdAt","2026-12-06T00:00:00Z");put("body",body)
                        put("attachments",buildJsonArray {if(i==0L||i==100L)add(buildJsonObject {put("id","shared-file");put("fileName","sample.txt");put("mimeType","text/plain");put("sizeBytes",file.size)})})
                    })})
                    put("attachmentHashes",buildJsonObject {if(hasFile)put("shared-file",hash)})
                }.toString()
                return E2eeLegacySnapshot(text,EncryptedEnvelope.digest(text.toByteArray()),count,if(hasFile)1 else 0)
            }
            var store=MlsLocalStore(db);store.initialize("alice");val initial=db.e2ee().state("alice")
            assertTrue(runCatching {LegacyPages(store).migrate("alice","chat",::fetch){_,_->downloads++;file.copyOf()}}.isFailure)
            assertEquals(100L,store.legacy.manifest("alice","chat")!!.getValue("pending").jsonObject.getValue("cursor").jsonPrimitive.long)
            assertNull(store.recoverySnapshot("alice"))
            db.close();db=open();store=MlsLocalStore(db);requests.clear()
            val result=LegacyPages(store).migrate("alice","chat",::fetch){_,_->downloads++;file.copyOf()}
            assertEquals(total,result.messages);assertEquals(1,result.files);assertEquals(1,downloads)
            assertEquals(listOf(0L,100L),requests.take(2));assertEquals(initial,db.e2ee().state("alice"))
            assertTrue(LegacyPages(store).migrate("alice","chat",::fetch){_,_->error("Saved file must be reused")}.alreadyImported)
            val snapshot=store.recoverySnapshot("alice",false)!!
            assertEquals(total,snapshot.getValue("records").jsonArray.size)
            assertFalse(snapshot.getValue("blobs").jsonArray.single().jsonObject.containsKey("ciphertext"))
            assertArrayEquals(file,EncryptedHistory(store).attachment("alice","chat","shared-file"))
            val active=store.legacy.manifest("alice","chat")!!.getValue("active").jsonObject
            db.e2ee().deleteSettingsPrefix("alice","legacy:chat:${active.getValue("id").jsonPrimitive.content}:blob:shared-file:")
            assertTrue(runCatching {LegacyPages(store).migrate("alice","chat",::fetch){_,_->error("No redownload on corrupt saved state")}}.isFailure)
        }finally {db.close();context.deleteDatabase(name)}
    }
}
