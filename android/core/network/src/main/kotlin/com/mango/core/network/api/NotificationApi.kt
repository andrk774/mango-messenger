package com.mango.core.network.api

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

@Serializable
data class InboxNotice(
    val id: String,
    val read: Boolean,
    val official: Boolean,
    val title: String,
    val body: String,
    val createdAt: String,
    val conversationId: String? = null,
    val taskId: String? = null,
    val messageId: String? = null,
)

@Serializable
data class NoticePage(val items: List<InboxNotice>, val unread: Int, val hasMore: Boolean)

@Serializable
data class NoticeAction(val action: String, val id: String? = null)

@Serializable
data class NoticeResult(val changed: Int)

@Serializable
data class NoticePreferences(
    val chats: Boolean,
    val tasks: Boolean,
    val service: Boolean,
    val team: Boolean,
    val quiet: Boolean,
    val from: Int,
    val to: Int,
    val zone: String,
)

interface NotificationApi {
    @GET("v1/notifications")
    suspend fun inbox(@Query("before") before: String?, @Query("unread") unread: Boolean): NoticePage

    @POST("v1/notifications/actions")
    suspend fun act(@Body request: NoticeAction): NoticeResult

    @GET("v1/notifications/settings")
    suspend fun settings(): NoticePreferences

    @POST("v1/notifications/settings")
    suspend fun save(@Body settings: NoticePreferences): NoticePreferences
}
