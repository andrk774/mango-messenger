package com.mango.backend.app

import com.mango.backend.common.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** RFC 8030 zero-length wakeups. The browser only receives a generic prompt to open Mango. */
internal class NoticeWebPush(
    private val db: Database,
    private val transport: suspend (HttpRequest) -> Int = { request ->
        withContext(Dispatchers.IO) { client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode() }
    },
) {
    companion object {
        private val client by lazy {
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build()
        }
        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        fun destination(value: String): URI {
            val uri = runCatching { URI(value) }.getOrNull() ?: invalid("Некорректная подписка")
            val host = uri.host ?: invalid("Нет адреса push-службы")
            val valid = when (host) {
                "fcm.googleapis.com" -> uri.rawPath.startsWith("/fcm/send/") || uri.rawPath.startsWith("/wp/")
                "updates.push.services.mozilla.com" -> uri.rawPath.startsWith("/wpush/")
                "web.push.apple.com" -> uri.rawPath.startsWith("/")
                else -> host.endsWith(".notify.windows.com") && uri.rawPath.startsWith("/")
            }
            if (!valid || uri.rawAuthority!=host || uri.scheme!="https" || uri.fragment!=null ||
                value.length>2048 || uri.normalize()!=uri) invalid("Push-служба не поддерживается")
            return uri
        }
    }

    private data class Key(val public: String,val private: ByteArray)
    private suspend fun key() = db.transaction { c ->
        fun existing() = c.queryOne("SELECT public_key,private_key FROM notice_vapid") {
            Key(it.getString(1),it.getBytes(2))
        }
        existing() ?: run {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val w = (pair.public as ECPublicKey).w
            val raw = byteArrayOf(4) + java.util.HexFormat.of().parseHex("%064x%064x".format(w.affineX,w.affineY))
            c.update("INSERT INTO notice_vapid(public_key,private_key) VALUES(?,?) ON CONFLICT DO NOTHING",
                encode(raw),pair.private.encoded)
            checkNotNull(existing())
        }
    }

    suspend fun publicKey() = key().public

    suspend fun subscribe(session: UUID, endpoint: String?) {
        endpoint?.let { destination(it) }
        db.transaction { c ->
            // A duplicate enable request must not discard a queued notification.
            c.queryOne("SELECT id FROM sessions WHERE id=? FOR UPDATE",session) { it.uuid("id") }
                ?: throw AppException.Conflict("Сессия изменилась. Войдите заново.")
            if (endpoint != null && c.queryOne(
                    "SELECT 1 FROM notice_subscription WHERE session_id=? AND endpoint=?",session,endpoint
                ) { true } == true) return@transaction
            c.update("DELETE FROM notice_subscription WHERE session_id=?",session)
            if (endpoint!=null) {
                // Possession of the full unguessable endpoint is required to rebind after login/rotation.
                c.update("DELETE FROM notice_subscription WHERE endpoint=?",endpoint)
                c.update("INSERT INTO notice_subscription(id,session_id,endpoint) VALUES (?,?,?)",
                    UUID.randomUUID(),session,endpoint)
            }
        }
    }

    private fun request(uri: URI,key: Key): HttpRequest {
        val expires = Instant.now().plusSeconds(3600).epochSecond
        val claims = """{"aud":"https://${uri.host}","exp":$expires,"sub":"https://messenger.mangoecosystem.ru/"}"""
        val header = """{"typ":"JWT","alg":"ES256"}"""
        val data = encode(header.toByteArray())+"."+encode(claims.toByteArray())
        val signer = Signature.getInstance("SHA256withECDSAinP1363Format")
        signer.initSign(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key.private)))
        signer.update(data.toByteArray())
        val token = data+"."+encode(signer.sign())
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
            .header("Authorization","vapid t=$token, k="+key.public)
            .header("TTL","300").header("Urgency","normal").POST(HttpRequest.BodyPublishers.noBody()).build()
    }

    private data class Delivery(val id: UUID,val notice: UUID,val endpoint: String,val active: Boolean,val attempts: Int)

    internal suspend fun sendOne(): Boolean {
        val work = db.transaction { c ->
            val row = c.queryOne("""SELECT w.subscription,w.notification_id,b.endpoint,w.attempts,
                (n.read_at IS NULL AND n.created_at>now()-interval '15 minutes' AND n.user_id=s.user_id AND $VISIBLE_NOTICE
                 AND s.expires_at>now() AND s.revoked_at IS NULL AND $NOTICE_AUDIENCE
                 AND notice_push_allowed(u.id,COALESCE(n.payload->>'kind','chats'))
                 AND (n.conversation_id IS NULL OR EXISTS(SELECT FROM conversation_members m
                    WHERE m.conversation_id=n.conversation_id AND m.user_id=u.id AND m.left_at IS NULL
                    AND (m.muted_until IS NULL OR m.muted_until<=now())))) eligible
                FROM notice_wakeup w JOIN notice_subscription b ON b.id=w.subscription
                JOIN sessions s ON s.id=b.session_id JOIN users u ON u.id=s.user_id
                JOIN notifications n ON n.id=w.notification_id
                WHERE w.due<=now() ORDER BY w.due LIMIT 1 FOR UPDATE OF w SKIP LOCKED""") {
                Delivery(it.uuid("subscription"),it.uuid("notification_id"),it.getString("endpoint"),
                    it.getBoolean("eligible"),it.getInt("attempts"))
            } ?: return@transaction null
            c.update("UPDATE notice_wakeup SET due=now()+interval '40 seconds', attempts=attempts+1 WHERE subscription=?",row.id)
            row
        } ?: return false
        val code = if (!work.active || work.attempts>=4) 204 else try {
            transport(request(destination(work.endpoint),key()))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { 503 }
        db.transaction { c ->
            if (code==404 || code==410) c.update("DELETE FROM notice_subscription WHERE id=?",work.id)
            else if (code in 200..299 || code in 400..499 && code!=429 || work.attempts>=3)
                c.update("DELETE FROM notice_wakeup WHERE subscription=? AND notification_id=?",work.id,work.notice)
        }
        return true
    }
}
