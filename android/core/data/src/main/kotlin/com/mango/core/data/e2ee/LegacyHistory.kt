package com.mango.core.data.e2ee

import com.mango.core.network.e2ee.E2eeLegacySnapshot
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.UUID

data class LegacyImportResult(val messages:Int,val files:Int,val sha256:String,val alreadyImported:Boolean=false)

/** Legacy authorship comes from the old server, never from MLS authentication.
 * Original DTOs remain inside the reading archive. This grants no deletion rights. */
class LegacyHistory(private val store:MlsLocalStore) {
    private fun JsonObject.str(key:String)=getValue(key).jsonPrimitive.content
    private fun args(vararg values:Pair<String,String>)=buildJsonObject {values.forEach {(k,v)->put(k,v)}}
    fun validate(source:E2eeLegacySnapshot,account:String,group:String):JsonObject {
        val bytes=source.content.toByteArray(Charsets.UTF_8)
        try {require(bytes.size<=9*1024*1024 && EncryptedEnvelope.digest(bytes)==source.sha256) {"Повреждён снимок старой истории"}}
        finally {bytes.fill(0)}
        val data=Json.parseToJsonElement(source.content).jsonObject
        require(data.getValue("version").jsonPrimitive.int==1 && data.str("accountId")==account && data.str("groupId")==group)
        val rows=data.getValue("messages").jsonArray;val hashes=data.getValue("attachmentHashes").jsonObject
        require(rows.size==source.messages && hashes.size==source.files)
        val ids=mutableSetOf<String>();val files=mutableSetOf<String>();var seq=0L
        for(element in rows) {
            val m=element.jsonObject;val next=m.getValue("seq").jsonPrimitive.long
            require(EncryptedEnvelope.id(m.str("id")) && ids.add(m.str("id")) && m.str("conversationId")==group && EncryptedEnvelope.id(m.str("senderId")) && next>seq)
            Instant.parse(m.str("createdAt"));seq=next
            for(a in m.getValue("attachments").jsonArray) {
                val id=a.jsonObject.str("id");require(EncryptedEnvelope.id(id) && hashes[id]?.jsonPrimitive?.content?.matches(Regex("[0-9a-f]{64}"))==true)
                files+=id
            }
        }
        require(files.size==source.files)
        return data
    }
    suspend fun migrate(account:String,group:String,fetch:suspend ()->E2eeLegacySnapshot,fetchFile:suspend (String,Long)->ByteArray):LegacyImportResult {
        val source=fetch();val data=validate(source,account,group)
        val prior=store.recoverySnapshot(account)
        val previous=prior?.get("records")?.jsonArray.orEmpty().filter {row->
            row.jsonObject.str("group_id")==group && Json.parseToJsonElement(row.jsonObject.str("content")).jsonObject["origin"]?.jsonPrimitive?.content=="legacy-import"
        }
        if(previous.isNotEmpty()) {
            check(previous.size==source.messages && previous.all {Json.parseToJsonElement(it.jsonObject.str("content")).jsonObject.str("sourceDigest")==source.sha256}) {"Исходная история изменилась после переноса. Сохранённая копия оставлена без изменений"}
            for((_,ref) in RecoveryPayload.references(JsonArray(previous)))EncryptedHistory(store).attachment(account,ref.first,ref.second.str("id")).fill(0)
            return LegacyImportResult(source.messages,source.files,source.sha256,true)
        }
        val rows=mutableListOf<JsonElement>();val blobs=mutableListOf<JsonElement>();val descriptors=mutableMapOf<String,JsonObject>()
        for(element in data.getValue("messages").jsonArray) {
            val original=element.jsonObject;val attachments=mutableListOf<JsonElement>()
            for(item in original.getValue("attachments").jsonArray) {
                val file=item.jsonObject;val id=file.str("id");var descriptor=descriptors[id]
                if(descriptor==null) {
                    val size=file.getValue("sizeBytes").jsonPrimitive.long
                    require(size in 1..EncryptedEnvelope.MAX_ATTACHMENT_BYTES.toLong()) {"Вложение старой истории превышает предел 8 МБ. Исходники сохранены"}
                    val bytes=fetchFile(id,size)
                    try {
                        val digest=data.getValue("attachmentHashes").jsonObject.str(id)
                        check(bytes.size.toLong()==size && EncryptedEnvelope.digest(bytes)==digest) {"Не прошла проверка старого вложения"}
                        val encrypted=store.stateless("attachment_encrypt",args("group_id" to group,"attachment_id" to id,"plaintext" to EncryptedEnvelope.encode(bytes)))
                        descriptor=buildJsonObject {
                            file.forEach {(k,v)->put(k,v)};put("key",encrypted.getValue("key"));put("nonce",encrypted.getValue("nonce"));put("contentHash",digest)
                            put("cipherHash",EncryptedEnvelope.digest(EncryptedEnvelope.decode(encrypted.str("ciphertext"))))
                        }
                        descriptors[id]=descriptor;blobs+=args("groupId" to group,"id" to id,"ciphertext" to encrypted.str("ciphertext"))
                    }finally{bytes.fill(0)}
                }else check(listOf("sizeBytes","fileName","mimeType").all {descriptor!![it]==file[it]}) {"Несовпадающие описания старого вложения"}
                attachments+=checkNotNull(descriptor)
            }
            val body=if(original["deletedAt"]?.takeUnless {it is JsonNull}!=null)"Сообщение удалено" else original["body"]?.jsonPrimitive?.contentOrNull?.takeIf {it.isNotEmpty()}
                ?: if(original.str("type")=="SYSTEM")"Системное событие" else if(attachments.isNotEmpty())"" else "Сообщение без текста"
            val message=EncryptedEnvelope.validate(buildJsonObject {
                put("version",1);put("id",original.getValue("id"));put("kind",if(attachments.isEmpty())"text" else "media");put("body",body)
                put("createdAt",original.getValue("createdAt"));put("replyToId",original["replyTo"]?.takeUnless {it is JsonNull}?.jsonObject?.get("messageId")?:JsonNull)
                if(attachments.isNotEmpty())put("attachments",JsonArray(attachments))
            })
            val content=buildJsonObject {
                put("kind","message");put("origin","legacy-import");put("sourceDigest",source.sha256);put("legacy",original)
                put("sender",args("account_id" to original.str("senderId"),"device_id" to "legacy-history"))
                put("plaintext",EncryptedEnvelope.encode(message.toString().toByteArray(Charsets.UTF_8)))
            }
            rows+=args("id" to "legacy-${original.str("id")}","group_id" to group,"content" to content.toString())
            RecoveryPayload.bounded(buildJsonObject {
                put("records",JsonArray(prior?.get("records")?.jsonArray.orEmpty()+rows));put("blobs",JsonArray(prior?.get("blobs")?.jsonArray.orEmpty()+blobs))
            }).fill(0)
        }
        val final=fetch();validate(final,account,group)
        check(final.sha256==source.sha256) {"История изменилась во время переноса. Повторите; исходники сохранены"}
        val plain=RecoveryPayload.bounded(buildJsonObject {put("version",2);put("account_id",account);put("records",JsonArray(rows));put("blobs",JsonArray(blobs))})
        try {
            val archiveId=UUID.randomUUID().toString();val key=store.stateless("recovery_key",buildJsonObject{}).str("key")
            val encrypted=store.stateless("history_encrypt",args("account_id" to account,"archive_id" to archiveId,"key" to key,"plaintext" to EncryptedEnvelope.encode(plain)))
            val archive=buildJsonObject {put("format","mango-history-v2");put("accountId",account);put("archiveId",archiveId);encrypted.forEach {(k,v)->put(k,v)}}
            EncryptedHistory(store).restore(account,archive.toString(),key)
        }finally{plain.fill(0)}
        return LegacyImportResult(rows.size,blobs.size,source.sha256)
    }
}
