package com.mango.core.data.e2ee

import kotlinx.serialization.json.*

/** Archive data only. Nothing in this format is a sending ratchet or trusted device. */
object RecoveryPayload {
    const val MAX_BYTES=16*1024*1024
    private fun JsonObject.str(key:String)=getValue(key).jsonPrimitive.content
    fun records(vararg lists:List<JsonElement>):JsonArray {
        val merged=linkedMapOf<String,JsonElement>()
        for(list in lists) {
            require(list.size<=100_000)
            for(element in list) {
                val row=element.jsonObject
                require(EncryptedEnvelope.id(row.str("id")) && EncryptedEnvelope.id(row.str("group_id")))
                val content=Json.parseToJsonElement(row.str("content")).jsonObject
                require(content.str("kind")=="message")
                val sender=content.getValue("sender").jsonObject
                require(EncryptedEnvelope.id(sender.str("account_id")) && EncryptedEnvelope.id(sender.str("device_id")))
                message(row)
                val key=row.str("group_id")+":"+row.str("id")
                merged[key]?.let { old ->
                    check(Json.parseToJsonElement(old.jsonObject.str("content"))==content) {"Архив содержит изменённую запись с прежним идентификатором"}
                }
                merged[key]=row
            }
        }
        require(merged.size<=100_000) {"Слишком много записей в архиве"}
        return JsonArray(merged.values.toList())
    }
    fun message(row:JsonObject):JsonObject {
        val content=Json.parseToJsonElement(row.str("content")).jsonObject
        return EncryptedEnvelope.validate(Json.parseToJsonElement(EncryptedEnvelope.decode(content.str("plaintext")).toString(Charsets.UTF_8)).jsonObject)
    }
    fun references(records:JsonArray):Map<String,Pair<String,JsonObject>> {
        val refs=linkedMapOf<String,Pair<String,JsonObject>>()
        for(element in records) {
            val row=element.jsonObject;val group=row.str("group_id")
            for(d in EncryptedEnvelope.attachments(message(row))) {
                val key=group+":"+d.str("id")
                check(refs[key]?.second.let {it==null || it==d}) {"Несовпадающие ключи одного вложения"}
                refs[key]=group to d
            }
        }
        return refs
    }
    fun blobs(records:JsonArray,vararg lists:List<JsonElement>):JsonArray {
        val refs=references(records);val merged=linkedMapOf<String,JsonElement>()
        for(list in lists) {
            require(list.size<=100_000)
            for(element in list) {
                val blob=element.jsonObject
                require(EncryptedEnvelope.id(blob.str("groupId")) && EncryptedEnvelope.id(blob.str("id")))
                require(blob.str("ciphertext").length<=11_184_840)
                val key=blob.str("groupId")+":"+blob.str("id")
                check(key in refs && merged[key].let {it==null || it.jsonObject.str("ciphertext")==blob.str("ciphertext")}) {"Вложение не соответствует истории"}
                merged[key]=blob
            }
        }
        return JsonArray(merged.values.toList())
    }
    fun bounded(value:JsonObject):ByteArray {
        val bytes=value.toString().toByteArray()
        require(bytes.size<=MAX_BYTES) {"Полная копия превышает 16 МБ. Архив не создан; сообщения и файлы сохранены на устройстве."}
        return bytes
    }
}
