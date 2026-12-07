package com.mango.core.data.e2ee

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mango.core.database.e2ee.E2eeDatabase
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
class RecoveryStoreTest {
    private fun db()=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),E2eeDatabase::class.java).allowMainThreadQueries().build()
    @Test fun multiMegabyteRecoverySurvivesStoreReopenWithoutMixingAccounts()=runTest {
        val db=db()
        try {
            val payload=buildJsonObject {put("synthetic","👗я".repeat(550_000))}
            MlsLocalStore(db).saveRecoverySnapshot("alice",payload)
            assertEquals(payload,MlsLocalStore(db).recoverySnapshot("alice"))
            assertNull(MlsLocalStore(db).recoverySnapshot("bob"))
        }finally {db.close()}
    }
    @Test fun failedImportRollsBackAllChunksAndManifest()=runTest {
        val db=db()
        try {
            val store=MlsLocalStore(db);val old=buildJsonObject {put("prior","x".repeat(200_000))}
            store.saveRecoverySnapshot("alice",old)
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_archive BEFORE INSERT ON e2ee_settings WHEN NEW.name='readonly-recovery-part-1' BEGIN SELECT RAISE(ABORT,'disk failure'); END")
            assertTrue(runCatching {store.saveRecoverySnapshot("alice",buildJsonObject {put("new","y".repeat(300_000))})}.isFailure)
            assertEquals(old,store.recoverySnapshot("alice"))
        }finally {db.close()}
    }
}
