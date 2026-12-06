package com.mango.core.data.e2ee

/** A protected conversation must never fall back to the legacy message transport. */
interface EncryptedChatGateway {
    suspend fun required(group: String): Boolean
    suspend fun send(group: String, text: String, reply: String?): String
    suspend fun sync(group: String): Int
    suspend fun sendAttachment(group: String, uri: android.net.Uri, caption: String?): String = error("Защищённые вложения недоступны")
    suspend fun attachment(group: String, id: String): java.io.File = error("Защищённое вложение недоступно")
}
