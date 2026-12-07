package com.mango.core.data.e2ee

import androidx.room.withTransaction
import com.mango.core.database.e2ee.E2eeDatabase
import com.mango.core.database.e2ee.E2eeSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** SQLCipher pages below CursorWindow limits. The active generation changes only
 * in the transaction committing its final verified page; MLS state is untouched. */
class LegacyPageStore(private val database:E2eeDatabase) {
    private val dao get()=database.e2ee()
    private fun JsonObject.str(k:String)=getValue(k).jsonPrimitive.content
    private fun objectOrNull(value:JsonElement?)=value?.takeUnless {it is JsonNull}?.jsonObject
    private fun key(group:String,suffix:String):String {
        require(EncryptedEnvelope.id(group));return "legacy:$group:$suffix"
    }
    private suspend fun manifestLocked(account:String,group:String)=dao.setting(account,key(group,"manifest"))?.let {Json.parseToJsonElement(it).jsonObject}
    suspend fun manifest(account:String,group:String)=withContext(Dispatchers.IO) {manifestLocked(account,group)}
    private suspend fun readValue(account:String,name:String):JsonObject? {
        val header=dao.setting(account,"$name:header")?.let {Json.parseToJsonElement(it).jsonObject}?:return null
        val size=header.getValue("bytes").jsonPrimitive.int;val count=header.getValue("parts").jsonPrimitive.int
        require(size in 1..16*1024*1024 && count==(size+65535)/65536)
        val bytes=ByteArray(size);var offset=0
        try {
            repeat(count){i->
                val encoded=checkNotNull(dao.setting(account,"$name:part:$i")) {"Потеряна часть переноса"}
                require(encoded.length<=87_384)
                val chunk=EncryptedEnvelope.decode(encoded)
                try {require(chunk.size==minOf(65536,size-offset));chunk.copyInto(bytes,offset);offset+=chunk.size}finally {chunk.fill(0)}
            }
            check(EncryptedEnvelope.digest(bytes)==header.str("sha256")) {"Повреждена сохранённая часть истории"}
            return Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
        }finally {bytes.fill(0)}
    }
    private suspend fun writeValue(account:String,name:String,value:JsonObject) {
        val bytes=value.toString().toByteArray(Charsets.UTF_8)
        try {
            require(bytes.size in 1..16*1024*1024) {"Часть истории превышает предел хранения"}
            check(dao.setting(account,"$name:header")==null) {"Часть истории уже записана"}
            val count=(bytes.size+65535)/65536
            repeat(count){i->
                val chunk=bytes.copyOfRange(i*65536,minOf(bytes.size,(i+1)*65536))
                try{dao.setting(E2eeSetting(account,"$name:part:$i",EncryptedEnvelope.encode(chunk)))}finally{chunk.fill(0)}
            }
            val header=buildJsonObject {put("bytes",bytes.size);put("parts",count);put("sha256",EncryptedEnvelope.digest(bytes))}
            dao.setting(E2eeSetting(account,"$name:header",header.toString()))
        }finally {bytes.fill(0)}
    }
    suspend fun value(account:String,group:String,run:String,suffix:String)=withContext(Dispatchers.IO) {
        require(EncryptedEnvelope.id(run));database.withTransaction {readValue(account,key(group,"$run:$suffix"))}
    }
    suspend fun commit(account:String,group:String,previous:JsonObject,next:JsonObject,records:JsonArray,blobs:JsonArray,sourceHash:String,complete:Boolean)=withContext(Dispatchers.IO) {
        database.withTransaction {
            val manifest=manifestLocked(account,group)?:buildJsonObject{}
            val pending=objectOrNull(manifest["pending"]);val active=objectOrNull(manifest["active"])
            if(pending?.str("id")==previous.str("id"))check(pending==previous) {"Прогресс переноса изменился"}
            else {
                check(previous.getValue("pages").jsonPrimitive.int==0 && previous.getValue("cursor").jsonPrimitive.long==0L)
                check(pending==null||pending.str("revision")!=previous.str("revision")) {"Перенос уже выполняется"}
            }
            val run=next.str("id");require(EncryptedEnvelope.id(run))
            for(row in records){
                val seen=key(group,"$run:seen:${row.jsonObject.str("id")}")
                check(dao.setting(account,seen)==null) {"Сообщение повторилось в другой части истории"}
                dao.setting(E2eeSetting(account,seen,"true"))
            }
            val page=buildJsonObject {put("records",records);put("sourceHash",sourceHash);put("blobIds",JsonArray(blobs.map {it.jsonObject.getValue("id")}))}
            writeValue(account,key(group,"$run:page:${previous.getValue("pages").jsonPrimitive.int}"),page)
            for(blob in blobs){val b=blob.jsonObject;require(EncryptedEnvelope.id(b.str("id")));writeValue(account,key(group,"$run:blob:${b.str("id")}"),b)}
            val target=buildJsonObject {put("active",if(complete)next else active?:JsonNull);put("pending",if(complete)JsonNull else next)}
            dao.setting(E2eeSetting(account,key(group,"manifest"),target.toString()))
            for(old in listOfNotNull(pending,if(complete)active else null))if(old.str("id")!=run)dao.deleteSettingsPrefix(account,key(group,old.str("id")+":"))
        }
    }
    suspend fun snapshot(account:String,includeBlobs:Boolean)=withContext(Dispatchers.IO) {
        database.withTransaction {
            val result=linkedMapOf<String,JsonObject>()
            for(name in dao.settingNames(account,"legacy:").filter {it.endsWith(":manifest")}) {
                val group=name.removePrefix("legacy:").removeSuffix(":manifest")
                val run=objectOrNull(manifestLocked(account,group)?.get("active"))?:continue
                val records=mutableListOf<JsonElement>();val blobs=mutableListOf<JsonElement>()
                repeat(run.getValue("pages").jsonPrimitive.int){i->
                    val page=checkNotNull(readValue(account,key(group,run.str("id")+":page:$i"))) {"Часть перенесённой истории отсутствует"}
                    records.addAll(page.getValue("records").jsonArray)
                    for(file in page.getValue("blobIds").jsonArray){val id=file.jsonPrimitive.content
                        blobs+=if(includeBlobs)checkNotNull(readValue(account,key(group,run.str("id")+":blob:$id"))) else buildJsonObject {put("id",id);put("groupId",group)}
                    }
                }
                result[group]=buildJsonObject {put("records",JsonArray(records));put("blobs",JsonArray(blobs))}
            }
            result
        }
    }
    suspend fun activeBlob(account:String,group:String,id:String)=withContext(Dispatchers.IO) {
        require(EncryptedEnvelope.id(id))
        database.withTransaction {
            val run=objectOrNull(manifestLocked(account,group)?.get("active"))?:return@withTransaction null
            readValue(account,key(group,run.str("id")+":blob:$id"))
        }
    }
    private suspend fun readingManifest(account:String)=readValue(account,"reading3:manifest")
    suspend fun readingSnapshot(account:String,includeBlobs:Boolean)=withContext(Dispatchers.IO) {
        database.withTransaction {
            val m=readingManifest(account)?:return@withTransaction null
            val run=m.str("run");require(EncryptedEnvelope.id(run))
            val pages=m.getValue("pages").jsonPrimitive.int;require(pages in 0..100000)
            val records=mutableListOf<JsonElement>()
            repeat(pages){i->records.addAll(checkNotNull(readValue(account,"reading3:$run:page:$i")).getValue("records").jsonArray)}
            check(records.size==m.getValue("messages").jsonPrimitive.int)
            val files=m.getValue("files").jsonArray
            val blobs=if(includeBlobs)JsonArray(files.indices.map {i->checkNotNull(readValue(account,"reading3:$run:blob:$i"))}) else files
            buildJsonObject {put("records",JsonArray(records));put("blobs",blobs)}
        }
    }
    suspend fun readingBlob(account:String,group:String,id:String)=withContext(Dispatchers.IO) {
        database.withTransaction {
            val m=readingManifest(account)?:return@withTransaction null
            val i=m.getValue("files").jsonArray.indexOfFirst {it.jsonObject.let {b->b.str("groupId")==group && b.str("id")==id}}
            if(i<0)null else checkNotNull(readValue(account,"reading3:${m.str("run")}:blob:$i"))
        }
    }
    suspend fun saveReadingSnapshot(account:String,value:JsonObject)=withContext(Dispatchers.IO) {
        val records=value.getValue("records").jsonArray;val blobs=value.getValue("blobs").jsonArray
        val pages=RecoveryParts.split(records,blobs).filter {it.getValue("records").jsonArray.isNotEmpty()}
        val run=java.util.UUID.randomUUID().toString()
        database.withTransaction {
            dao.deleteSettingsPrefix(account,"reading3:")
            pages.forEachIndexed {i,p->writeValue(account,"reading3:$run:page:$i",p)}
            blobs.forEachIndexed {i,b->writeValue(account,"reading3:$run:blob:$i",b.jsonObject)}
            writeValue(account,"reading3:manifest",buildJsonObject {put("run",run);put("pages",pages.size);put("messages",records.size);put("files",JsonArray(blobs.map {b->buildJsonObject {put("groupId",b.jsonObject.getValue("groupId"));put("id",b.jsonObject.getValue("id"))}}))})
            dao.deleteRecoveryParts(account)
            dao.deleteSettingsPrefix(account,"readonly-recovery")
        }
    }
}
