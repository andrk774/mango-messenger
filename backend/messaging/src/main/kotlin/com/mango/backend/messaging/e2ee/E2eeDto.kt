package com.mango.backend.messaging.e2ee

import kotlinx.serialization.Serializable

@Serializable data class E2eeDeviceRequest(val deviceId: String, val signingKey: String,
    val sessionId:String="", val challenge:String="", val signature:String="")
@Serializable data class E2eeSessionChallenge(val sessionId:String, val challenge:String)
@Serializable data class E2eeDeviceDto(val accountId: String, val deviceId: String, val signingKey: String, val canManage: Boolean = false)
@Serializable data class E2eeDevices(val items: List<E2eeDeviceDto>)
@Serializable data class E2eePackageRequest(val id: String, val keyPackage: String)
@Serializable data class E2eePackageDto(val id: String, val deviceId: String, val keyPackage: String, val available: Boolean = true)
@Serializable data class E2eeBootstrap(val deviceId: String)
@Serializable data class E2eeStatus(val active: Boolean, val included: Boolean, val epoch: Long? = null, val revokedDeviceIds: List<String> = emptyList())
@Serializable data class E2eeAccountDevice(val deviceId: String, val signingKey: String, val revoked: Boolean, val pendingGroups: List<String>)
@Serializable data class E2eeAccountDevices(val items: List<E2eeAccountDevice>)
@Serializable data class E2eeRevocation(val deviceId: String, val revoked: Boolean, val pendingGroups: List<String>)
@Serializable data class E2eeLegacySnapshot(val content:String,val sha256:String,val messages:Int,val files:Int)
@Serializable data class E2eeRelayRequest(
    val deviceId: String, val operationId: String, val epoch: Long, val kind: String,
    val ciphertext: String, val welcome: String? = null, val members: List<String>? = null,
)
@Serializable data class E2eeReceipt(val sequence: Long, val epoch: Long)
@Serializable data class E2eeDelivery(val eventId: String, val sequence: Long, val kind: String, val ciphertext: String)
@Serializable data class E2eeDeliveries(val items: List<E2eeDelivery>)
@Serializable data class E2eeBlobRequest(val deviceId: String, val ciphertext: String)
@Serializable data class E2eeBlobDto(val id: String, val ciphertext: String, val sha256: String)
