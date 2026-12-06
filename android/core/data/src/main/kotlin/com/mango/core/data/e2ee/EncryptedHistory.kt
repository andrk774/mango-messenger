package com.mango.core.data.e2ee

import kotlinx.serialization.json.*
import java.util.UUID

data class HistoryArchive(val archive:String,val key:String,val count:Int,val files:Int=0)
data class RecoveredFile(val id:String,val fileName:String,val mimeType:String,val available:Boolean)
data class RecoveredMessage(val group:String,val sender:String,val body:String,val date:String,val files:List<RecoveredFile> = emptyList(),val fromLegacy:Boolean=false)

/** A verified, self-contained reading copy. Never restores MLS sending state. */
class EncryptedHistory(private val store:MlsLocalStore) {
    private fun JsonObject.str(key:String)=getValue(key).jsonPrimitive.content
    private fun args(vararg pairs:Pair<String,String>)=buildJsonObject {pairs.forEach {(k,v)->put(k,v)}}
    private suspend fun snapshot(account:String,includeBlobs:Boolean=true):JsonObject {
        val prior=store.recoverySnapshot(account,includeBlobs)
        val records=RecoveryPayload.records((store.setting(account,"readonly-history") as? JsonArray).orEmpty(),prior?.get("records")?.jsonArray.orEmpty())
        return buildJsonObject {put("records",records);put("blobs",if(includeBlobs)RecoveryPayload.blobs(records,prior?.get("blobs")?.jsonArray.orEmpty()) else JsonArray(prior?.get("blobs")?.jsonArray.orEmpty()))}
    }
    internal suspend fun records(account:String):List<JsonObject> = snapshot(account,false).getValue("records").jsonArray.map {it.jsonObject}
    private suspend fun decrypt(group:String,d:JsonObject,blob:JsonObject?):ByteArray {
        check(blob!=null && blob.str("groupId")==group && blob.str("id")==d.str("id")) {"В архиве отсутствует вложение: ${d.str("fileName")}"}
        val cipher=blob.str("ciphertext");require(cipher.length<=11_184_840)
        val bytes=EncryptedEnvelope.decode(cipher)
        check(bytes.size.toLong()==d.getValue("sizeBytes").jsonPrimitive.long+16 && EncryptedEnvelope.digest(bytes)==d.str("cipherHash")) {"Повреждено вложение: ${d.str("fileName")}"}
        val result=store.stateless("attachment_decrypt",args("group_id" to group,"attachment_id" to d.str("id"),"key" to d.str("key"),"nonce" to d.str("nonce"),"ciphertext" to cipher))
        val plain=EncryptedEnvelope.decode(result.str("plaintext"))
        if(plain.size.toLong()!=d.getValue("sizeBytes").jsonPrimitive.long || EncryptedEnvelope.digest(plain)!=d.str("contentHash")) {
            plain.fill(0);error("Не прошла проверка вложения: ${d.str("fileName")}")
        }
        return plain
    }
    suspend fun export(account:String,fetch:suspend (String,String)->String):HistoryArchive {
        val identity=store.existingIdentity(account)
        check(store.uploads(account).isEmpty()) {"Сначала завершите отправку вложений: они ещё находятся в очереди"}
        val live=store.allHistory(account).mapNotNull {row->
            val content=Json.parseToJsonElement(row.content).jsonObject
            if(content["kind"]?.jsonPrimitive?.content!="message")return@mapNotNull null
            val saved=buildJsonObject {content.forEach {(k,v)->put(k,v)};put("sender",if(row.outgoing)identity else content.getValue("sender"))}
            buildJsonObject {put("id",row.messageId);put("group_id",row.groupId);put("content",saved.toString())}
        }
        val prior=snapshot(account,false);val records=RecoveryPayload.records(prior.getValue("records").jsonArray,live)
        val blobs=mutableListOf<JsonElement>()
        var budget=RecoveryParts.split(records,JsonArray(emptyList())).sumOf {it.toString().toByteArray(Charsets.UTF_8).size.toLong()}
        for((_,ref) in RecoveryPayload.references(records)) {
            val(group,d)=ref
            require(budget+(d.getValue("sizeBytes").jsonPrimitive.long+18)/3*4+1024<=RecoveryParts.MAX_PAYLOAD_BYTES) {"Архив превышает 96 МБ данных; исходная история сохранена"}
            val saved=store.recoveryBlob(account,group,d.str("id"))
                ?: args("groupId" to group,"id" to d.str("id"),"ciphertext" to fetch(group,d.str("id")))
            decrypt(group,d,saved).fill(0);blobs+=args("groupId" to group,"id" to d.str("id"),"ciphertext" to saved.str("ciphertext"))
            budget+=blobs.last().toString().toByteArray(Charsets.UTF_8).size+32
        }
        val key=store.stateless("recovery_key",buildJsonObject {}).str("key")
        val archive=RecoveryParts.encode(account,UUID.randomUUID().toString(),key,records,JsonArray(blobs),store::stateless)
        return HistoryArchive(archive,key,records.size,blobs.size)
    }
    suspend fun restore(account:String,text:String,key:String):Int {
        val payload=RecoveryParts.decode(account,text,key,store::stateless)
        val records=RecoveryPayload.records(payload.records)
        val blobs=RecoveryPayload.blobs(records,payload.blobs)
        if(payload.complete) {
            require(records.size==payload.records.size && blobs.size==payload.blobs.size) {"Архив содержит повторяющиеся записи"}
            val lookup=blobs.associate {it.jsonObject.let {b->(b.str("groupId")+":"+b.str("id")) to b}}
            for((binding,ref) in RecoveryPayload.references(records))decrypt(ref.first,ref.second,lookup[binding]).fill(0)
        }
        store.mergeRecoverySnapshot(account,records,blobs)
        return records.size
    }
    suspend fun attachment(account:String,group:String,id:String):ByteArray {
        val data=snapshot(account,false);val ref=checkNotNull(RecoveryPayload.references(data.getValue("records").jsonArray)["$group:$id"]) {"Вложение не найдено в архиве"}
        return decrypt(group,ref.second,store.recoveryBlob(account,group,id))
    }
    suspend fun messages(account:String):List<RecoveredMessage> {
        val data=snapshot(account,false);val blobs=data.getValue("blobs").jsonArray.map {it.jsonObject}
        return data.getValue("records").jsonArray.map {element->
            val row=element.jsonObject;val content=Json.parseToJsonElement(row.str("content")).jsonObject;val msg=RecoveryPayload.message(row)
            val files=EncryptedEnvelope.attachments(msg).map {d->RecoveredFile(d.str("id"),d.str("fileName"),d.str("mimeType"),blobs.any {it.str("groupId")==row.str("group_id") && it.str("id")==d.str("id")})}
            RecoveredMessage(row.str("group_id"),content.getValue("sender").jsonObject.str("account_id"),msg.str("body"),msg.str("createdAt"),files,content["origin"]?.jsonPrimitive?.content=="legacy-import")
        }
    }
}
