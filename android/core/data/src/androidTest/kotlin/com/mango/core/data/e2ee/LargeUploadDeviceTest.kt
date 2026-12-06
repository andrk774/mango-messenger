package com.mango.core.data.e2ee

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mango.core.database.EncryptedDatabaseFactory
import com.mango.core.database.e2ee.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LargeUploadDeviceTest {
    private fun cleanup(context:Context,name:String) {
        context.deleteDatabase(name)
        // Only this test's randomly named key/lock files are disposable.
        for(suffix in listOf(".key",".key.bak",".key.new",".lock"))
            java.io.File(context.noBackupFilesDir,"database-keys/$name$suffix").delete()
    }
    @Test fun eightMiBAttachmentPlanSurvivesEncryptedDatabaseReopen()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="e2ee-upload-test-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,E2eeDatabase::class.java,name).openHelperFactory(EncryptedDatabaseFactory(context)).build()
        var db=open()
        try {
            // Real maximum-size ciphertext shape + multibyte filename, synthetic data only.
            val raw=ByteArray(8*1024*1024+16) { (it%251).toByte() }
            val content="{\"filename\":\"Песня 🎵\",\"ciphertext\":\""+java.util.Base64.getEncoder().encodeToString(raw)+"\"}"
            raw.fill(0)
            val value=E2eeUpload("synthetic-alice","synthetic-operation","synthetic-group",content,1)
            MlsLocalStore(db).stageUpload(value)
            db.close();db=open()
            val store=MlsLocalStore(db)
            assertEquals(listOf(value),store.uploads("synthetic-alice"));assertTrue(store.uploads("synthetic-bob").isEmpty())
            store.finishUpload("synthetic-alice","synthetic-operation");assertTrue(store.uploads("synthetic-alice").isEmpty())
        }finally {db.close();cleanup(context,name)}
    }

    @Test fun largeRecoveryReopensAndFailedReplacementPreservesPriorArchive()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="e2ee-recovery-test-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,E2eeDatabase::class.java,name).openHelperFactory(EncryptedDatabaseFactory(context)).build()
        var db=open()
        try {
            val prior=buildJsonObject {put("synthetic","🔐я".repeat(550_000))}
            MlsLocalStore(db).saveRecoverySnapshot("synthetic-alice",prior)
            db.close();db=open()
            val store=MlsLocalStore(db)
            assertEquals(prior,store.recoverySnapshot("synthetic-alice"))
            assertNull(store.recoverySnapshot("synthetic-bob"))
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_archive BEFORE INSERT ON e2ee_settings WHEN NEW.name='readonly-recovery-part-1' BEGIN SELECT RAISE(ABORT,'synthetic disk failure'); END")
            assertTrue(runCatching {store.saveRecoverySnapshot("synthetic-alice",buildJsonObject {put("replacement","b".repeat(200_000))})}.isFailure)
            assertEquals(prior,store.recoverySnapshot("synthetic-alice"))
        }finally {db.close();cleanup(context,name)}
    }
}
