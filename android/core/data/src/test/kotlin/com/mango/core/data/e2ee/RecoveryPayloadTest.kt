package com.mango.core.data.e2ee

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RecoveryPayloadTest {
    private fun record(id:String="message",body:String="hello",media:Boolean=false):JsonObject {
        val message=buildJsonObject {
            put("version",1);put("id",id);put("kind",if(media)"media" else "text");put("body",body);put("createdAt","2026-12-05T00:00:00Z")
            if(media)put("attachments",buildJsonArray {add(buildJsonObject {
                put("id","photo");put("fileName","photo.png");put("mimeType","image/png");put("sizeBytes",1)
                put("key",EncryptedEnvelope.encode(ByteArray(32)));put("nonce",EncryptedEnvelope.encode(ByteArray(12)))
                put("cipherHash","a".repeat(64));put("contentHash","b".repeat(64))
            })})
        }
        val content=buildJsonObject {
            put("kind","message");put("sender",buildJsonObject {put("account_id","alice");put("device_id","phone")})
            put("plaintext",EncryptedEnvelope.encode(message.toString().toByteArray()))
        }
        return buildJsonObject {put("id",id);put("group_id","chat");put("content",content.toString())}
    }
    private fun rejected(block:()->Unit){assertTrue(runCatching(block).isFailure)}
    @Test fun mergePreservesOldRecordsAndRejectsChangedId(){
        val old=record("old");val latest=record()
        val rows=RecoveryPayload.records(listOf(old),listOf(latest,old))
        assertEquals(2,rows.size)
        rejected {RecoveryPayload.records(rows,listOf(record("old","changed")))}
        rejected {RecoveryPayload.records(listOf(buildJsonObject {put("id","invalid")}))}
    }
    @Test fun filesAreBoundToMessageAndConversation(){
        val rows=RecoveryPayload.records(listOf(record(media=true)))
        assertEquals(setOf("chat:photo"),RecoveryPayload.references(rows).keys)
        val blob=buildJsonObject {put("groupId","chat");put("id","photo");put("ciphertext","sealed")}
        assertEquals(1,RecoveryPayload.blobs(rows,listOf(blob,blob)).size)
        rejected {RecoveryPayload.blobs(rows,listOf(buildJsonObject {put("groupId","other");put("id","photo");put("ciphertext","sealed")}))}
        rejected {RecoveryPayload.blobs(rows,listOf(blob),listOf(buildJsonObject {put("groupId","chat");put("id","photo");put("ciphertext","changed")}))}
    }
    @Test fun oversizedArchiveFailsExplicitly(){
        rejected {RecoveryPayload.bounded(buildJsonObject {put("data","x".repeat(RecoveryPayload.MAX_BYTES))})}
        assertTrue(RecoveryPayload.bounded(buildJsonObject {put("records",JsonArray(emptyList()))}).isNotEmpty())
    }
}
