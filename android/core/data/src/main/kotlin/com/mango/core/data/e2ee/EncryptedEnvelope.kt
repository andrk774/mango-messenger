package com.mango.core.data.e2ee

import com.mango.core.model.MessageType
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64

/** Versioned application data authenticated by MLS. Never passed to the HTTP relay. */
object EncryptedEnvelope {
    const val MAX_ATTACHMENT_BYTES = 8 * 1024 * 1024
    fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun decode(value: String): ByteArray = Base64.getDecoder().decode(value)
    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    fun id(value: String) = value.matches(Regex("[a-zA-Z0-9-]{1,128}"))
    fun attachment(a: JsonObject): JsonObject {
        require(id(a.string("id")))
        val name=a.string("fileName")
        require(name.isNotEmpty() && name.length<=255 && name.none { it.code<32 || it=='/' || it=='\\' })
        require(a.string("mimeType").let {it.length<=127 && it.matches(Regex("[a-z0-9.+-]+/[a-z0-9.+-]+"))})
        require(a.getValue("sizeBytes").jsonPrimitive.long in 1..MAX_ATTACHMENT_BYTES.toLong())
        for(field in listOf("cipherHash","contentHash")) require(a.string(field).matches(Regex("[0-9a-f]{64}")))
        for((key,size) in listOf("key" to 32,"nonce" to 12)) {
            val text=a.string(key);require(text.length<=64)
            val bytes=decode(text);require(bytes.size==size && encode(bytes)==text)
        }
        return a
    }
    fun validate(m: JsonObject): JsonObject {
        require(m["version"]?.jsonPrimitive?.int==1 && id(m.string("id")))
        require(m.string("kind") in listOf("text","media") && m.string("body").length<=16000)
        Instant.parse(m.string("createdAt"))
        m["replyToId"]?.takeUnless {it is JsonNull}?.let { require(it.jsonPrimitive.isString && it.jsonPrimitive.content.length<=300) }
        val files=attachments(m)
        if(m.string("kind")=="media") {
            require(files.size in 1..10 && files.map {it.string("id")}.distinct().size==files.size)
            files.forEach(::attachment)
        } else require(m.string("body").isNotBlank() && files.isEmpty())
        return m
    }
    fun attachments(m: JsonObject): List<JsonObject> = m["attachments"]?.jsonArray?.map {it.jsonObject}.orEmpty()
    fun type(m: JsonObject): MessageType {
        val types=attachments(m).map { a -> when {
            a.string("mimeType").startsWith("image/") -> MessageType.IMAGE
            a.string("mimeType").startsWith("video/") -> MessageType.VIDEO
            a.string("mimeType").startsWith("audio/") -> MessageType.VOICE
            else -> MessageType.FILE
        } }
        return if(types.isEmpty())MessageType.TEXT else if(types.distinct().size==1)types.first() else MessageType.FILE
    }
}
