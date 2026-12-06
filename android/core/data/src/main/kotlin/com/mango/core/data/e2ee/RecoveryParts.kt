package com.mango.core.data.e2ee

import kotlinx.serialization.json.*

/** Each independently authenticated part remains within the existing core bound.
 * An authenticated manifest binds the complete ordered set before publication. */
object RecoveryParts {
    const val MAX_ARCHIVE_BYTES=128*1024*1024
    const val MAX_PAYLOAD_BYTES=96*1024*1024
    private fun JsonObject.str(k:String)=getValue(k).jsonPrimitive.content
    private fun args(vararg pairs:Pair<String,String>)=buildJsonObject {pairs.forEach {(k,v)->put(k,v)}}
    fun split(records:JsonArray,blobs:JsonArray):List<JsonObject> {
        val parts=mutableListOf<JsonObject>();var batch=mutableListOf<JsonElement>();var size=0;var total=0L
        fun add(rows:List<JsonElement>,files:List<JsonElement>) {
            val value=buildJsonObject {put("records",JsonArray(rows));put("blobs",JsonArray(files))}
            val n=value.toString().toByteArray(Charsets.UTF_8).size;total+=n
            require(n<=RecoveryPayload.MAX_BYTES-1024 && total<=MAX_PAYLOAD_BYTES) {"Архив превышает предел 96 МБ данных; исходная история сохранена"}
            parts+=value
        }
        for(row in records) {
            val n=row.toString().toByteArray(Charsets.UTF_8).size
            if(batch.isNotEmpty()&&(size+n>4*1024*1024||batch.size==100)){add(batch,emptyList());batch=mutableListOf();size=0}
            batch.add(row);size+=n
        }
        if(batch.isNotEmpty())add(batch,emptyList())
        blobs.forEach {add(emptyList(),listOf(it))}
        if(parts.isEmpty())add(emptyList(),emptyList())
        return parts
    }
    suspend fun encode(account:String,archiveId:String,key:String,records:JsonArray,blobs:JsonArray,crypto:suspend(String,JsonObject)->JsonObject):String {
        val chunks=split(records,blobs)
        suspend fun encrypt(id:String,value:JsonObject):JsonObject {
            val bytes=RecoveryPayload.bounded(value)
            try {
                val plaintext=EncryptedEnvelope.encode(bytes)
                val encrypted=crypto("history_encrypt",args("account_id" to account,"archive_id" to id,"key" to key,"plaintext" to plaintext))
                val check=crypto("history_decrypt",args("account_id" to account,"archive_id" to id,"key" to key,"nonce" to encrypted.str("nonce"),"ciphertext" to encrypted.str("ciphertext")))
                check(check.str("plaintext")==plaintext) {"Проверка архива не прошла"}
                return encrypted
            }finally{bytes.fill(0)}
        }
        val size=chunks.sumOf {it.toString().toByteArray(Charsets.UTF_8).size.toLong()}
        if(size+1024<=RecoveryPayload.MAX_BYTES) {
            val payload=buildJsonObject {put("version",2);put("account_id",account);put("records",records);put("blobs",blobs)}
            val encrypted=encrypt(archiveId,payload)
            return buildJsonObject {put("format","mango-history-v2");put("accountId",account);put("archiveId",archiveId);encrypted.forEach {(k,v)->put(k,v)}}.toString()
        }
        val parts=mutableListOf<JsonElement>();val descriptors=mutableListOf<JsonElement>()
        for((index,chunk) in chunks.withIndex()) {
            val id="$archiveId-p-$index"
            val payload=buildJsonObject {put("version",3);put("account_id",account);put("archive_id",archiveId);put("index",index);chunk.forEach {(k,v)->put(k,v)}}
            val part=encrypt(id,payload);parts.add(part)
            descriptors+=buildJsonObject {put("id",id);put("nonce",part.str("nonce"));put("sha256",EncryptedEnvelope.digest(EncryptedEnvelope.decode(part.str("ciphertext"))))}
        }
        val manifest=encrypt(archiveId,buildJsonObject {put("version",3);put("account_id",account);put("archive_id",archiveId);put("parts",JsonArray(descriptors));put("messages",records.size);put("files",blobs.size)})
        val result=buildJsonObject {put("format","mango-history-v3");put("accountId",account);put("archiveId",archiveId);put("manifest",manifest);put("parts",JsonArray(parts))}.toString()
        require(result.toByteArray(Charsets.UTF_8).size<=MAX_ARCHIVE_BYTES) {"Архив превышает 128 МБ"}
        return result
    }
    data class Decoded(val records:JsonArray,val blobs:JsonArray,val complete:Boolean)
    suspend fun decode(account:String,text:String,key:String,crypto:suspend(String,JsonObject)->JsonObject):Decoded {
        require(text.length<=MAX_ARCHIVE_BYTES && text.toByteArray(Charsets.UTF_8).size<=MAX_ARCHIVE_BYTES) {"Архив слишком большой"}
        val outer=Json.parseToJsonElement(text).jsonObject;val archiveId=outer.str("archiveId")
        require(outer.str("accountId")==account && EncryptedEnvelope.id(archiveId) && outer.str("format") in listOf("mango-history-v1","mango-history-v2","mango-history-v3")) {"Архив другого аккаунта или неизвестного формата"}
        var total=0L
        suspend fun decrypt(id:String,part:JsonObject):JsonObject {
            require(part.str("ciphertext").length<=23_000_000)
            val out=crypto("history_decrypt",args("account_id" to account,"archive_id" to id,"key" to key,"nonce" to part.str("nonce"),"ciphertext" to part.str("ciphertext")))
            val plain=EncryptedEnvelope.decode(out.str("plaintext"));total+=plain.size
            try {require(plain.size<=RecoveryPayload.MAX_BYTES && total<=MAX_PAYLOAD_BYTES);return Json.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject}finally{plain.fill(0)}
        }
        if(outer.str("format")!="mango-history-v3") {
            val payload=decrypt(archiveId,outer);val version=if(outer.str("format")=="mango-history-v2")2 else 1
            require(payload.str("account_id")==account && payload.getValue("version").jsonPrimitive.int==version)
            return Decoded(payload.getValue("records").jsonArray,if(version==2)payload.getValue("blobs").jsonArray else JsonArray(emptyList()),version==2)
        }
        val manifest=decrypt(archiveId,outer.getValue("manifest").jsonObject)
        require(manifest.str("account_id")==account && manifest.str("archive_id")==archiveId && manifest.getValue("version").jsonPrimitive.int==3)
        val descriptors=manifest.getValue("parts").jsonArray;val parts=outer.getValue("parts").jsonArray
        require(descriptors.size in 1..8192 && parts.size==descriptors.size) {"Неполный архив"}
        val records=mutableListOf<JsonElement>();val blobs=mutableListOf<JsonElement>()
        for(index in parts.indices) {
            val d=descriptors[index].jsonObject;val part=parts[index].jsonObject;val id="$archiveId-p-$index"
            require(d.str("id")==id && d.str("nonce")==part.str("nonce") && part.str("ciphertext").length<=23_000_000 && EncryptedEnvelope.digest(EncryptedEnvelope.decode(part.str("ciphertext")))==d.str("sha256")) {"Нарушен состав или порядок частей архива"}
            val p=decrypt(id,part)
            require(p.getValue("version").jsonPrimitive.int==3 && p.str("account_id")==account && p.str("archive_id")==archiveId && p.getValue("index").jsonPrimitive.int==index)
            val rows=p.getValue("records").jsonArray;val files=p.getValue("blobs").jsonArray
            require(rows.size<=100 && files.size<=1)
            records.addAll(rows);blobs.addAll(files);require(records.size<=100000 && blobs.size<=100000)
        }
        require(records.size==manifest.getValue("messages").jsonPrimitive.int && blobs.size==manifest.getValue("files").jsonPrimitive.int) {"Не совпадает размер архива"}
        return Decoded(JsonArray(records),JsonArray(blobs),true)
    }
}
