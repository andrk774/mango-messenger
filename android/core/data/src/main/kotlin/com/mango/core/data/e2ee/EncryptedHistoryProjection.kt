package com.mango.core.data.e2ee

import androidx.room.withTransaction
import com.mango.core.database.MangoDatabase
import com.mango.core.database.entity.MessageEntity
import com.mango.core.database.entity.AttachmentEntity
import com.mango.core.database.e2ee.E2eeHistory
import com.mango.core.data.mapper.senderEntity
import com.mango.core.model.*
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.Base64

/** Projects locally authenticated archives and live MLS history into the same chat.
 * Archive provenance is retained; a reading copy never becomes a live event.
 */
internal class EncryptedHistoryProjection(private val store:MlsLocalStore, private val database:MangoDatabase) {
    private val json=Json
    private fun JsonObject.str(key:String)=getValue(key).jsonPrimitive.content
    suspend fun project(account:String,group:String):Int {
        if(database.conversationDao().findById(group)==null)return 0
        val identity=store.existingIdentity(account)
        val uploads=store.uploads(account).filter {it.groupId==group}
        val pending=(store.pending(account).map {it.operationId}+uploads.map {it.operationId}).toSet()
        var count=0
        val recovered=EncryptedHistory(store).records(account).filter {it.str("group_id")==group}
        val rows=recovered.map { r ->
            val message=RecoveryPayload.message(r)
            E2eeHistory(account,r.str("id"),group,r.str("content"),false,Instant.parse(message.str("createdAt")).toEpochMilli())
        }.toMutableList()
        val restoredRows=rows.toSet()
        rows+=store.history(account,group)
        for(upload in uploads) if(rows.none {it.messageId==upload.operationId}) {
            val message=json.parseToJsonElement(upload.content).jsonObject.getValue("message")
            rows+=E2eeHistory(account,upload.operationId,group,buildJsonObject {put("kind","message");put("plaintext",EncryptedEnvelope.encode(message.toString().toByteArray()))}.toString(),true,upload.createdAt)
        }
        for(row in rows) {
            val content=json.parseToJsonElement(row.content).jsonObject
            if(content["kind"]?.jsonPrimitive?.content!="message")continue
            val msg=runCatching {EncryptedEnvelope.validate(json.parseToJsonElement(String(Base64.getDecoder().decode(content.str("plaintext")),Charsets.UTF_8)).jsonObject)}.getOrNull()?:continue
            val operation=msg.str("id");if(!operation.matches(Regex("[a-zA-Z0-9-]{1,128}")))continue
            val sender=if(row.outgoing)identity else content.getValue("sender").jsonObject
            val senderId=sender.str("account_id")
            val restored=row in restoredRows
            val original=if(restored && content["origin"]?.jsonPrimitive?.content=="legacy-import")content["legacy"]?.jsonObject else null
            val origin=if(!restored)null else if(original!=null)"legacy" else "recovery"
            val stable=if(original!=null)operation else "e2ee-${sender.str("device_id")}-$operation"
            val text=msg.str("body");if(text.length>16000)continue
            val timestamp=runCatching {Instant.parse(msg.str("createdAt")).toEpochMilli()}.getOrNull()?:continue
            for(descriptor in if(restored)emptyList() else EncryptedEnvelope.attachments(msg)) {
                val key="attachment-${descriptor.str("id")}";val value=buildJsonObject {put("groupId",group);put("descriptor",descriptor)}
                val old=store.setting(account,key)
                check(old==null || old==value) {"Идентификатор защищённого вложения повторно использован"}
                if(old==null)store.setting(account,key,value)
            }
            database.withTransaction {
                if(database.userDao().currentUserId()!=account)return@withTransaction
                if(database.userDao().findById(senderId)==null)database.userDao().upsert(senderEntity(senderId,"Участник",null))
                val existing=database.messageDao().findById(stable)
                if(restored && existing!=null && existing.historyOrigin==null && stable.startsWith("e2ee-"))return@withTransaction
                // A retried/replayed application ID cannot replace already displayed content.
                if(existing!=null&&existing.historyOrigin==null&&original==null&&(existing.body!=text||existing.senderId!=senderId))return@withTransaction
                val queued=row.outgoing&&row.messageId in pending
                val conversation=database.conversationDao().findById(group) ?: return@withTransaction
                database.conversationDao().upsertFromServer(conversation.copy(e2eeRequired=true))
                val reply=original?.get("replyTo")?.takeUnless {it is JsonNull}?.jsonObject
                val edited=original?.get("editedAt")?.takeUnless {it is JsonNull}?.jsonPrimitive?.content?.let {Instant.parse(it).toEpochMilli()}
                val deleted=original?.get("deletedAt")?.takeUnless {it is JsonNull}?.jsonPrimitive?.content?.let {Instant.parse(it).toEpochMilli()}
                if(restored || existing?.historyOrigin!=null)database.attachmentDao().deleteForMessage(stable)
                database.messageDao().upsert(MessageEntity(stable,group,senderId,stable,if(queued)null else original?.get("seq")?.jsonPrimitive?.long?:row.createdAt,
                    EncryptedEnvelope.type(msg),text,reply?.get("messageId")?.jsonPrimitive?.content,reply?.get("senderName")?.takeUnless {it is JsonNull}?.jsonPrimitive?.content,
                    reply?.get("textSnapshot")?.takeUnless {it is JsonNull}?.jsonPrimitive?.content,null,null,
                    if(queued)MessageDeliveryStatus.PENDING else MessageDeliveryStatus.SENT,
                    if(queued)SyncStatus.PENDING else SyncStatus.SYNCED,null,edited,deleted,timestamp,origin))
                for(a in EncryptedEnvelope.attachments(msg))database.attachmentDao().upsert(AttachmentEntity(
                    (if(restored)"e2ee-archive-" else "e2ee-")+a.str("id"),stable,null,a.str("mimeType"),a.getValue("sizeBytes").jsonPrimitive.long,a.str("fileName"),null,null,
                    a["width"]?.jsonPrimitive?.intOrNull,a["height"]?.jsonPrimitive?.intOrNull,a["durationMs"]?.jsonPrimitive?.longOrNull,
                    if(queued)0f else 1f,if(queued)SyncStatus.PENDING else SyncStatus.SYNCED,timestamp))
            }
            count++
        }
        return count
    }
}
