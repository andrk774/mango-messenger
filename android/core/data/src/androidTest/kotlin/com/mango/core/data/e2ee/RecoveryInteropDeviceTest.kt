package com.mango.core.data.e2ee

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mango.core.database.EncryptedDatabaseFactory
import com.mango.core.database.e2ee.E2eeDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RecoveryInteropDeviceTest {
    @Test fun webMultipartArchiveRestoresOfflineOnGalaxyAndExportsForWeb()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val folder=File(context.filesDir,"recovery-interop")
        val input=Json.parseToJsonElement(File(folder,"web.json").readText()).jsonObject
        val archive=input.getValue("archive").jsonPrimitive.content;val key=input.getValue("key").jsonPrimitive.content
        val outer=Json.parseToJsonElement(archive).jsonObject
        assertEquals("mango-history-v3",outer.getValue("format").jsonPrimitive.content)
        val name="recovery-interop-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,E2eeDatabase::class.java,name).openHelperFactory(EncryptedDatabaseFactory(context)).build()
        var db=open()
        try {
            var store=MlsLocalStore(db);store.initialize("alice");val state=db.e2ee().state("alice")
            var history=EncryptedHistory(store)
            assertEquals(1400,history.restore("alice",archive,key))
            assertEquals(state,db.e2ee().state("alice"));assertNull(store.recoverySnapshot("bob"))
            db.close();db=open();store=MlsLocalStore(db);history=EncryptedHistory(store)
            assertEquals(1400,history.messages("alice").size)
            assertTrue(history.messages("alice").all {it.body.startsWith("3:")})
            assertArrayEquals("one shared synthetic file".toByteArray(),history.attachment("alice","chat","shared-file"))
            val broken=buildJsonObject {outer.forEach {(k,v)->put(k,v)};put("parts",JsonArray(outer.getValue("parts").jsonArray.dropLast(1)))}
            assertTrue(runCatching {history.restore("alice",broken.toString(),key)}.isFailure)
            assertTrue(runCatching {history.restore("bob",archive,key)}.isFailure)
            assertEquals(1400,history.messages("alice").size);assertEquals(state,db.e2ee().state("alice"))
            // A failure in the middle of the SQLCipher transaction must preserve all old pages.
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_reading BEFORE INSERT ON e2ee_settings WHEN NEW.name LIKE 'reading3:%:page:1:part:0' BEGIN SELECT RAISE(ABORT,'synthetic disk failure'); END")
            assertTrue(runCatching {history.restore("alice",archive,key)}.isFailure)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_reading")
            assertEquals(1400,history.messages("alice").size)
            assertArrayEquals("one shared synthetic file".toByteArray(),history.attachment("alice","chat","shared-file"))
            assertEquals(1400,history.restore("alice",archive,key))
            val output=history.export("alice"){_,_->error("No network allowed during offline export")}
            assertEquals("mango-history-v3",Json.parseToJsonElement(output.archive).jsonObject.getValue("format").jsonPrimitive.content)
            File(folder,"native.json").writeText(buildJsonObject {put("archive",output.archive);put("key",output.key);put("count",output.count);put("files",output.files)}.toString())
            assertEquals(state,db.e2ee().state("alice"))
        }finally {db.close();context.deleteDatabase(name)}
    }
}
