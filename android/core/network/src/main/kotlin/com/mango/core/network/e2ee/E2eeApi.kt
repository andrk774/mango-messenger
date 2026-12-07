package com.mango.core.network.e2ee

import kotlinx.serialization.Serializable
import com.mango.core.common.readUpTo
import retrofit2.Response
import retrofit2.http.*

@Serializable data class E2eeRelayRequest(
    val deviceId: String, val operationId: String, val epoch: Long, val kind: String,
    val ciphertext: String, val welcome: String? = null, val members: List<String>? = null,
)
@Serializable data class E2eeReceipt(val sequence: Long, val epoch: Long)
@Serializable data class E2eeDelivery(val eventId: String, val sequence: Long, val kind: String, val ciphertext: String)
@Serializable data class E2eeDeliveries(val items: List<E2eeDelivery>)
@Serializable data class E2eeDevice(val accountId: String, val deviceId: String, val signingKey: String, val canManage: Boolean = false)
@Serializable data class E2eeDevices(val items: List<E2eeDevice>)
@Serializable data class E2eeRegister(val deviceId: String, val signingKey: String, val sessionId:String, val challenge:String, val signature:String)
@Serializable data class E2eeSessionChallenge(val sessionId:String,val challenge:String)
@Serializable data class E2eePackage(val id: String, val keyPackage: String)
@Serializable data class E2eePackageResult(val id: String, val deviceId: String, val keyPackage: String, val available: Boolean = true)
@Serializable data class E2eeDeviceId(val deviceId: String)
@Serializable data class E2eeStatus(val active: Boolean, val included: Boolean, val epoch: Long? = null, val revokedDeviceIds: List<String> = emptyList())
@Serializable data class E2eeAccountDevice(val deviceId:String,val signingKey:String,val revoked:Boolean,val pendingGroups:List<String>)
@Serializable data class E2eeAccountDevices(val items:List<E2eeAccountDevice>)
@Serializable data class E2eeRevocation(val deviceId:String,val revoked:Boolean,val pendingGroups:List<String>)
@Serializable data class E2eeLegacySnapshot(val content:String,val sha256:String,val messages:Int,val files:Int)
@Serializable data class E2eeBlobRequest(val deviceId: String, val ciphertext: String)
@Serializable data class E2eeBlob(val id: String, val ciphertext: String, val sha256: String)

/** Only ciphertext/public routing fields. Not enabled by production chat code yet. */
interface E2eeApi {
    @GET("v1/e2ee/session-challenge") suspend fun sessionChallenge():Response<E2eeSessionChallenge>
    @GET("v1/e2ee/conversations/{group}/legacy-snapshot") suspend fun legacySnapshot(@Path("group") group:String,@Query("deviceId") device:String):Response<E2eeLegacySnapshot>
    @GET("v1/e2ee/conversations/{group}/legacy-page") suspend fun legacyPage(@Path("group") group:String,@Query("deviceId") device:String,@Query("after") after:Long,@Query("revision") revision:String?):Response<E2eeLegacySnapshot>
    @GET("v1/attachments/{id}/url") suspend fun legacyFileUrl(@Path("id") id:String):Response<com.mango.core.network.dto.DownloadUrlDto>
    @GET("v1/e2ee/devices") suspend fun accountDevices():Response<E2eeAccountDevices>
    @POST("v1/e2ee/devices/{device}/revoke") suspend fun revoke(@Path("device") target:String,@Body request:E2eeDeviceId):Response<E2eeRevocation>
    @PUT("v1/e2ee/conversations/{group}/blobs/{blob}") suspend fun upload(@Path("group") group: String, @Path("blob") blob: String, @Body request: E2eeBlobRequest): Response<E2eeBlob>
    @GET("v1/e2ee/conversations/{group}/blobs/{blob}") suspend fun download(@Path("group") group: String, @Path("blob") blob: String, @Query("deviceId") device: String): Response<E2eeBlob>
    @POST("v1/e2ee/devices") suspend fun register(@Body request: E2eeRegister): Response<E2eeDevice>
    @POST("v1/e2ee/devices/{device}/packages") suspend fun publish(@Path("device") device: String, @Body request: E2eePackage): Response<E2eePackageResult>
    @GET("v1/e2ee/conversations/{group}/devices") suspend fun devices(@Path("group") group: String): Response<E2eeDevices>
    @GET("v1/e2ee/conversations/{group}/status") suspend fun status(@Path("group") group: String, @Query("deviceId") device: String): Response<E2eeStatus>
    @POST("v1/e2ee/conversations/{group}/bootstrap") suspend fun bootstrap(@Path("group") group: String, @Body request: E2eeDeviceId): Response<E2eeReceipt>
    @POST("v1/e2ee/conversations/{group}/packages/{target}/claim") suspend fun claim(@Path("group") group: String, @Path("target") target: String, @Query("deviceId") device: String, @Query("operationId") operation: String, @Body request: E2eeDeviceId): Response<E2eePackageResult>
    @POST("v1/e2ee/conversations/{group}/events")
    suspend fun deliver(@Path("group") group: String, @Body body: E2eeRelayRequest): Response<E2eeReceipt>

    @GET("v1/e2ee/conversations/{group}/events")
    suspend fun events(@Path("group") group: String, @Query("deviceId") device: String,
        @Query("after") after: Long): Response<E2eeDeliveries>
}

class E2eeHttpException(val status: Int, val bindingRequired: Boolean = false): IllegalStateException("E2EE relay HTTP $status; encrypted operation retained")

class E2eeRemoteDataSource @javax.inject.Inject constructor(private val api: E2eeApi,private val transfer:com.mango.core.network.api.BlobTransferApi) {
    suspend fun legacySnapshot(group:String,device:String)=api.legacySnapshot(group,device).requireBody()
    suspend fun legacyPage(group:String,device:String,after:Long,revision:String?)=api.legacyPage(group,device,after,revision).requireBody()
    suspend fun legacyFile(id:String,expectedSize:Long):ByteArray=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        require(expectedSize in 1..8L*1024*1024)
        val ticket=api.legacyFileUrl(id).requireBody()
        val uri=java.net.URI(ticket.url)
        check(!uri.isAbsolute && uri.rawAuthority==null && uri.path=="/v1/attachments/$id/content" && ticket.sizeBytes==expectedSize) {"Некорректная ссылка старого вложения"}
        transfer.download(ticket.url).requireBody().use {body->
            check(body.contentLength()<=expectedSize) {"Размер старого вложения изменился"}
            val bytes=body.byteStream().use {it.readUpTo(expectedSize.toInt()+1)}
            if(bytes.size.toLong()!=expectedSize){bytes.fill(0);error("Не удалось полностью загрузить старое вложение")}
            bytes
        }
    }
    suspend fun accountDevices()=api.accountDevices().requireBody().items
    suspend fun revoke(target:String,actor:String)=api.revoke(target,E2eeDeviceId(actor)).requireBody()
    suspend fun upload(group: String, blob: String, device: String, ciphertext: String) = api.upload(group,blob,E2eeBlobRequest(device,ciphertext)).requireBody()
    suspend fun download(group: String, blob: String, device: String) = api.download(group,blob,device).requireBody()
    private fun <T> Response<T>.requireBody(): T {
        // Never echo arbitrary server error text (it may contain reflected input).
        if (!isSuccessful) {
            val binding=errorBody()?.use { error ->
                if(code()!=403)return@use false
                val bytes=error.byteStream().readUpTo(4097)
                bytes.size<=4096 && runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).let {value->
                        (value as? kotlinx.serialization.json.JsonObject)?.get("code")==kotlinx.serialization.json.JsonPrimitive("E2EE_SESSION_BINDING_REQUIRED")
                    }
                }.getOrDefault(false)
            }==true
            throw E2eeHttpException(code(),binding)
        }
        return checkNotNull(body()) { "Empty E2EE relay response" }
    }
    suspend fun deliver(group: String, body: E2eeRelayRequest) = api.deliver(group, body).requireBody()
    suspend fun events(group: String, device: String, after: Long) = api.events(group, device, after).requireBody()
    suspend fun sessionChallenge() = api.sessionChallenge().requireBody()
    suspend fun register(device: String, key: String, challenge:E2eeSessionChallenge, signature:String) = api.register(E2eeRegister(device,key,challenge.sessionId,challenge.challenge,signature)).requireBody()
    suspend fun publish(device: String, request: E2eePackage) = api.publish(device,request).requireBody()
    suspend fun devices(group: String) = api.devices(group).requireBody().items
    suspend fun status(group: String, device: String) = api.status(group,device).requireBody()
    suspend fun bootstrap(group: String, device: String) = api.bootstrap(group,E2eeDeviceId(device)).requireBody()
    suspend fun claim(group: String, target: String, device: String, operation: String) = api.claim(group,target,device,operation,E2eeDeviceId(device)).requireBody()
}
