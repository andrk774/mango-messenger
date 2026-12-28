package com.mango.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mango.core.database.entity.AttachmentEntity
import com.mango.core.model.SyncStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AttachmentOrderTest {
    @Test fun twentyFilesWithSameTimestampKeepSelectionOrderAfterReopeningDatabase() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "attachment-order.db"
        context.deleteDatabase(name)
        fun open() = Room.databaseBuilder(context, MangoDatabase::class.java, name).allowMainThreadQueries().build()
        val ids = (20 downTo 1).map { "file-${it.toString().padStart(2, '0')}" }
        var db = open()
        try {
            ids.forEachIndexed { order, id -> db.attachmentDao().upsert(AttachmentEntity(id, "message", null, "image/jpeg", 10, "$id.jpg", null, null, null, null, null, null, SyncStatus.PENDING, 100, order)) }
            db.attachmentDao().updateStatus(ids[7], SyncStatus.FAILED, 0f)
            db.close(); db = open()
            assertEquals(ids, db.attachmentDao().forMessages(listOf("message")).map { it.id })
            db.attachmentDao().updateStatus(ids[7], SyncStatus.PENDING, 0f)
            assertEquals(ids, db.attachmentDao().forMessages(listOf("message")).map { it.id })
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
