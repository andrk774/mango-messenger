package com.mango.core.data.e2ee

import com.mango.core.network.e2ee.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

/** Caller holds AccountGuard's owner lease through the challenge and exact retry.
 * A new login may bind the same local key, but cannot revive a revoked device.
 */
@Singleton
class E2eeSessionBinding @Inject constructor(private val store:MlsLocalStore, private val remote:E2eeRemoteDataSource) {
    private val gate=Mutex()
    suspend fun bind(account:String)=gate.withLock {
        val identity=store.existingIdentity(account)
        val device=identity.getValue("device_id").jsonPrimitive.content
        val key=identity.getValue("signing_key").jsonPrimitive.content
        for(attempt in 0..1) {
            val challenge=remote.sessionChallenge()
            val proof=store.apply(account,"session_proof",buildJsonObject {put("session_id",challenge.sessionId);put("challenge",challenge.challenge)})
            try {
                val result=remote.register(device,key,challenge,proof.getValue("signature").jsonPrimitive.content)
                check(result.accountId==account && result.deviceId==device && result.signingKey==key) {"Неверный ответ привязки устройства"}
                return@withLock
            }catch(e:E2eeHttpException){if(attempt==1 || e.status!=409)throw e}
        }
    }
    suspend fun <T> execute(account:String, operation:suspend ()->T):T {
        try{return operation()}
        catch(e:E2eeHttpException) {
            if(e.status!=403 || !e.bindingRequired)throw e
            bind(account)
            return operation()
        }
    }
}
