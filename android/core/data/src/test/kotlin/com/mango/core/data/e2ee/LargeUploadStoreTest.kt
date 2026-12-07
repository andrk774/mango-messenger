package com.mango.core.data.e2ee

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mango.core.database.e2ee.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
class LargeUploadStoreTest {
    @Test fun legacyLargeUnicodeRowsRemainReadableAndIsolated()=runTest {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),E2eeDatabase::class.java).allowMainThreadQueries().build()
        try {
            val content="{\"synthetic\":\""+"я🎵".repeat(600_000)+"\"}"
            val existing=E2eeUpload("alice","operation","group",content,42)
            // Use the old writer directly: no migration or re-upload is required.
            db.e2ee().upload(existing)
            val store=MlsLocalStore(db)
            assertEquals(listOf(existing),store.uploads("alice"));assertTrue(store.uploads("bob").isEmpty())
            store.finishUpload("bob","operation");assertEquals(listOf(existing),store.uploads("alice"))
            store.finishUpload("alice","operation");assertTrue(store.uploads("alice").isEmpty())
        } finally {db.close()}
    }
    @Test fun oversizedPlansAreRejectedBeforeInsertion()=runTest {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),E2eeDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store=MlsLocalStore(db)
            assertTrue(runCatching {store.stageUpload(E2eeUpload("alice","operation","group","x".repeat(12*1024*1024+1),0))}.isFailure)
            assertTrue(store.uploads("alice").isEmpty())
        } finally {db.close()}
    }
}
