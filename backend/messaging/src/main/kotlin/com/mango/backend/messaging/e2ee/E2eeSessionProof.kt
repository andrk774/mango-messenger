package com.mango.backend.messaging.e2ee

import com.mango.backend.common.*
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.sql.Connection
import java.util.Base64
import java.util.UUID

/** A public device ID or copied verification card is not proof of possession. */
internal object E2eeSessionProof {
    private val random = SecureRandom()
    private val base64 = Base64.getEncoder()
    fun challenge(c: Connection, user: UUID, session: UUID): E2eeSessionChallenge {
        c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE", user) { true }
        if (!c.accountSessionAllowed(user, session)) throw AppException.Unauthorized()
        val nonce = base64.encodeToString(ByteArray(32).also(random::nextBytes))
        c.update("DELETE FROM e2ee_session_challenges WHERE expires_at<now()")
        c.update("""INSERT INTO e2ee_session_challenges(session_id,nonce,expires_at) VALUES (?,?,now()+interval '5 minutes')
            ON CONFLICT(session_id) DO UPDATE SET nonce=excluded.nonce,expires_at=excluded.expires_at""",session,nonce)
        return E2eeSessionChallenge(session.toString(),nonce)
    }
    fun verify(c: Connection,user: UUID,session: UUID,request: E2eeDeviceRequest) {
        c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE", user) { true }
        if (!c.accountSessionAllowed(user,session)) throw AppException.Unauthorized()
        if (request.sessionId != session.toString()) throw AppException.Conflict("Сеанс обновился. Повторите подключение устройства")
        val nonce = c.queryOne("SELECT nonce FROM e2ee_session_challenges WHERE session_id=? AND expires_at>now() FOR UPDATE",session) {it.getString(1)}
        if (nonce == null || nonce != request.challenge) throw AppException.Conflict("Подтверждение устройства истекло. Повторите подключение")
        val valid = runCatching {
            val raw = Base64.getDecoder().decode(request.signingKey)
            val signature = Base64.getDecoder().decode(request.signature)
            require(raw.size==32 && signature.size==64 && base64.encodeToString(signature)==request.signature)
            val prefix=byteArrayOf(0x30,0x2a,0x30,0x05,0x06,0x03,0x2b,0x65,0x70,0x03,0x21,0x00)
            val key=KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(prefix+raw))
            Signature.getInstance("Ed25519").run {
                initVerify(key)
                update("mango-e2ee-session-v1\n$user\n$session\n${request.deviceId}\n$nonce".toByteArray(Charsets.UTF_8))
                verify(signature)
            }
        }.getOrDefault(false)
        if (!valid) throw AppException.Forbidden("Не удалось подтвердить ключ устройства")
    }
    fun bind(c:Connection,user:UUID,session:UUID,device:UUID) {
        for (id in c.sessionFamily(session)) {
            val previous=c.queryOne("SELECT e2ee_device_id FROM sessions WHERE id=? AND user_id=?",id,user) {it.getObject(1,UUID::class.java)}
            if(previous!=null && previous!=device) throw AppException.Conflict("Сеанс уже принадлежит другому устройству")
            c.update("UPDATE sessions SET e2ee_device_id=? WHERE id=? AND user_id=?",device,id,user)
        }
        c.update("DELETE FROM e2ee_session_challenges WHERE session_id=?",session)
    }
}
