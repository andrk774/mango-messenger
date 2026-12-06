package com.mango.core.data.e2ee

import com.mango.core.network.e2ee.E2eeLegacySnapshot
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.UUID

/** Resumable, revision-bound legacy reading copy. The source and sending keys
 * remain intact on cancellation, quota failure or a changed server revision. */
class LegacyPages(private val store:MlsLocalStore) {
    private fun JsonObject.str(k:String)=getValue(k).jsonPrimitive.content
    private fun JsonObject.long(k:String)=getValue(k).jsonPrimitive.long
    private fun obj(value:JsonElement?)=value?.takeUnless {it is JsonNull}?.jsonObject
    private fun args(vararg v:Pair<String,String>)=buildJsonObject {v.forEach {(k,s)->put(k,s)}}
    fun validate(source:E2eeLegacySnapshot,account:String,group:String,after:Long,revision:String?):JsonObject {
        val bytes=source.content.toByteArray(Charsets.UTF_8)
        try {require(bytes.size<=2*1024*1024 && EncryptedEnvelope.digest(bytes)==source.sha256) {"Повреждена часть старой истории"}}finally{bytes.fill(0)}
        val p=Json.parseToJsonElement(source.content).jsonObject
        require(p.long("version")==2L && p.str("accountId")==account && p.str("groupId")==group && p.long("afterSeq")==after)
        require(p.str("revision").matches(Regex("[0-9]{1,19}")) && p.str("revision").toLongOrNull()?.let {it>=0}==true && (revision==null || p.str("revision")==revision))
        require(p.long("total") in 0..100_000 && p.long("nextSeq")>=after)
        val complete=p.getValue("complete").jsonPrimitive.boolean
        val rows=p.getValue("messages").jsonArray;val hashes=p.getValue("attachmentHashes").jsonObject
        require(rows.size<=100 && rows.size==source.messages && hashes.size==source.files)
        val ids=mutableSetOf<String>();val files=mutableSetOf<String>();var seq=after
        for(element in rows){val m=element.jsonObject
            require(EncryptedEnvelope.id(m.str("id")) && ids.add(m.str("id")) && m.str("conversationId")==group && EncryptedEnvelope.id(m.str("senderId")) && m.long("seq")>seq)
            Instant.parse(m.str("createdAt"));seq=m.long("seq")
            for(item in m.getValue("attachments").jsonArray){val id=item.jsonObject.str("id")
                require(EncryptedEnvelope.id(id) && hashes[id]?.jsonPrimitive?.content?.matches(Regex("[0-9a-f]{64}"))==true);files+=id
            }
        }
        require(seq==p.long("nextSeq") && (complete||seq>after) && files.size==source.files)
        return p
    }
    suspend fun verify(account:String,group:String,run:JsonObject) {
        var count=0L;var files=0L;var last=0L;var chain="0".repeat(64)
        require(run.long("pages") in 1..100_001)
        repeat(run.long("pages").toInt()){i->
            val page=checkNotNull(store.legacy.value(account,group,run.str("id"),"page:$i")) {"Потеряна часть переноса"}
            val records=RecoveryPayload.records(page.getValue("records").jsonArray)
            for(row in records){val r=row.jsonObject;val c=Json.parseToJsonElement(r.str("content")).jsonObject
                check(r.str("group_id")==group && c.str("sourceRevision")==run.str("revision") && c.getValue("legacy").jsonObject.long("seq")>last)
                last=c.getValue("legacy").jsonObject.long("seq")
            }
            val refs=RecoveryPayload.references(records)
            for((_,ref) in refs){val d=ref.second;val blob=checkNotNull(store.legacy.value(account,group,run.str("id"),"blob:${d.str("id")}"))
                check(blob.getValue("descriptor")==d && EncryptedEnvelope.digest(EncryptedEnvelope.decode(blob.str("ciphertext")))==d.str("cipherHash")) {"Повреждено сохранённое вложение"}
            }
            val blobIds=page.getValue("blobIds").jsonArray.map {it.jsonPrimitive.content}
            check(blobIds.distinct().size==blobIds.size && blobIds.all {"$group:$it" in refs})
            check(page.str("sourceHash").matches(Regex("[0-9a-f]{64}")))
            count+=records.size;files+=blobIds.size;chain=EncryptedEnvelope.digest((chain+page.str("sourceHash")).toByteArray())
        }
        check(count==run.long("messages") && files==run.long("files") && last==run.long("cursor") && chain==run.str("digest")) {"Неверный прогресс переноса"}
    }
    suspend fun migrate(account:String,group:String,fetch:suspend (Long,String?)->E2eeLegacySnapshot,fetchFile:suspend (String,Long)->ByteArray):LegacyImportResult {
        require(EncryptedEnvelope.id(account)&&EncryptedEnvelope.id(group))
        val first=fetch(0,null);val firstPage=validate(first,account,group,0,null)
        val manifest=store.legacy.manifest(account,group)
        val active=obj(manifest?.get("active"));val pending=obj(manifest?.get("pending"))
        if(active?.str("revision")==firstPage.str("revision")){
            verify(account,group,active)
            return LegacyImportResult(active.long("messages").toInt(),active.long("files").toInt(),active.str("digest"),true)
        }
        var run=if(pending?.str("revision")==firstPage.str("revision"))pending else buildJsonObject {
            put("id",UUID.randomUUID().toString());put("revision",firstPage.str("revision"));put("cursor",0);put("pages",0);put("messages",0);put("files",0);put("total",firstPage.getValue("total"));put("digest","0".repeat(64))
        }
        check(run.long("total")==firstPage.long("total"))
        if(run.long("pages")>0)verify(account,group,run)
        while(true){
            val source=if(run.long("cursor")==0L)first else fetch(run.long("cursor"),run.str("revision"))
            val page=validate(source,account,group,run.long("cursor"),run.str("revision"));check(page.long("total")==run.long("total"))
            val records=mutableListOf<JsonElement>();val blobs=mutableListOf<JsonElement>();val descriptors=mutableMapOf<String,JsonObject>()
            for(element in page.getValue("messages").jsonArray){
                val original=element.jsonObject;val attachments=mutableListOf<JsonElement>()
                for(item in original.getValue("attachments").jsonArray){val file=item.jsonObject;val id=file.str("id")
                    var descriptor=descriptors[id]?:store.legacy.value(account,group,run.str("id"),"blob:$id")?.get("descriptor")?.jsonObject
                    val hash=page.getValue("attachmentHashes").jsonObject.str(id)
                    if(descriptor==null){
                        val size=file.long("sizeBytes");require(size in 1..EncryptedEnvelope.MAX_ATTACHMENT_BYTES.toLong()) {"Вложение больше 8 МБ требует отдельного переноса. Прогресс и исходники сохранены"}
                        val bytes=fetchFile(id,size)
                        try {
                            check(bytes.size.toLong()==size && EncryptedEnvelope.digest(bytes)==hash) {"Не прошла проверка старого вложения"}
                            val encrypted=store.stateless("attachment_encrypt",args("group_id" to group,"attachment_id" to id,"plaintext" to EncryptedEnvelope.encode(bytes)))
                            descriptor=buildJsonObject {file.forEach {(k,v)->put(k,v)};put("key",encrypted.getValue("key"));put("nonce",encrypted.getValue("nonce"));put("contentHash",hash);put("cipherHash",EncryptedEnvelope.digest(EncryptedEnvelope.decode(encrypted.str("ciphertext"))))}
                            blobs+=buildJsonObject {put("groupId",group);put("id",id);put("ciphertext",encrypted.str("ciphertext"));put("descriptor",descriptor!!)}
                        }finally {bytes.fill(0)}
                    }else check(listOf("sizeBytes","fileName","mimeType").all {descriptor!![it]==file[it]} && descriptor.str("contentHash")==hash) {"Несовпадающие описания старого вложения"}
                    descriptors[id]=checkNotNull(descriptor);attachments+=descriptor
                }
                val body=if(original["deletedAt"]?.takeUnless {it is JsonNull}!=null)"Сообщение удалено" else original["body"]?.jsonPrimitive?.contentOrNull?.takeIf {it.isNotEmpty()}
                    ?:if(original["type"]?.jsonPrimitive?.content=="SYSTEM")"Системное событие" else if(attachments.isNotEmpty())"" else "Сообщение без текста"
                val message=EncryptedEnvelope.validate(buildJsonObject {put("version",1);put("id",original.getValue("id"));put("kind",if(attachments.isEmpty())"text" else "media");put("body",body);put("createdAt",original.getValue("createdAt"));put("replyToId",obj(original["replyTo"])?.get("messageId")?:JsonNull);if(attachments.isNotEmpty())put("attachments",JsonArray(attachments))})
                val content=buildJsonObject {put("kind","message");put("origin","legacy-import");put("sourceDigest",source.sha256);put("sourceRevision",run.str("revision"));put("legacy",original);put("sender",args("account_id" to original.str("senderId"),"device_id" to "legacy-history"));put("plaintext",EncryptedEnvelope.encode(message.toString().toByteArray()))}
                records+=args("id" to "legacy-${original.str("id")}","group_id" to group,"content" to content.toString())
            }
            val next=buildJsonObject {run.forEach {(k,v)->put(k,v)};put("cursor",page.getValue("nextSeq"));put("pages",run.long("pages")+1);put("messages",run.long("messages")+records.size);put("files",run.long("files")+blobs.size);put("digest",EncryptedEnvelope.digest((run.str("digest")+source.sha256).toByteArray()))}
            check(next.long("messages")<=next.long("total"))
            val complete=page.getValue("complete").jsonPrimitive.boolean
            if(complete){check(next.long("messages")==next.long("total"));validate(fetch(next.long("cursor"),run.str("revision")),account,group,next.long("cursor"),run.str("revision"))}
            store.legacy.commit(account,group,run,next,JsonArray(records),JsonArray(blobs),source.sha256,complete)
            run=next
            if(complete)return LegacyImportResult(run.long("messages").toInt(),run.long("files").toInt(),run.str("digest"))
        }
    }
}
