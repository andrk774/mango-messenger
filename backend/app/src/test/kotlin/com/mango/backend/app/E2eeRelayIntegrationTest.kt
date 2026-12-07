package com.mango.backend.app

import com.mango.backend.auth.CurrentUserResponse
import com.mango.backend.auth.TokenPairResponse
import com.mango.backend.messaging.*
import com.mango.backend.messaging.e2ee.*
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.client.statement.HttpResponse
import io.ktor.http.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID
import com.mango.backend.common.ApiJson
import com.mango.backend.common.update
import kotlinx.serialization.json.*
import kotlin.test.*

/** Relay tests deliberately use opaque MLS-shaped bytes. Real MLS/authentication is tested in Rust/WASM.
 * The server must never claim it can authenticate/decrypt an MLS application payload.
 */
class E2eeRelayIntegrationTest : IntegrationTestBase() {
    @Test fun `device binding requires a fresh session-bound signature and forbids device impersonation`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c)
        val other=c.postAs(s.a,"/v1/auth/login",com.mango.backend.auth.LoginRequest("e2ee-a@example.com","ТестовыйПароль-2026")).body<TokenPairResponse>()
        val path="/v1/e2ee/conversations/${s.group}/status?deviceId=${s.ad}"
        val unbound=c.get(path){bearerAuth(other.accessToken)}
        assertEquals(HttpStatusCode.Forbidden,unbound.status)
        assertEquals("E2EE_SESSION_BINDING_REQUIRED",unbound.body<ErrorResponse>().code)
        val proof=c.signed(other,E2eeDeviceRequest(s.ad.toString(),b64.encodeToString(ByteArray(32){1})))
        suspend fun send(token:TokenPairResponse,body:E2eeDeviceRequest)=c.post("/v1/e2ee/devices") {bearerAuth(token.accessToken);contentType(ContentType.Application.Json);setBody(body)}
        assertEquals(HttpStatusCode.Forbidden,send(other,proof.copy(signature=b64.encodeToString(ByteArray(64)))).status)
        assertEquals(HttpStatusCode.Conflict,send(s.a,proof).status)
        assertEquals(HttpStatusCode.Forbidden,send(other,proof.copy(deviceId=UUID.randomUUID().toString())).status)
        assertEquals(HttpStatusCode.OK,send(other,proof).status)
        assertEquals(HttpStatusCode.Conflict,send(other,proof).status)
        assertEquals(HttpStatusCode.OK,c.get(path){bearerAuth(other.accessToken)}.status)
    }

    @Test fun `device revocation closes current and rotated login tokens without logging out other devices`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c)
        val target=c.postAs(s.a,"/v1/auth/login",com.mango.backend.auth.LoginRequest("e2ee-a@example.com","ТестовыйПароль-2026")).body<TokenPairResponse>()
        val device=UUID.randomUUID()
        assertEquals(HttpStatusCode.OK,c.postAs(target,"/v1/e2ee/devices",E2eeDeviceRequest(device.toString(),b64.encodeToString(ByteArray(32){8}))).status)
        val rotated=c.postAs(target,"/v1/auth/refresh",com.mango.backend.auth.RefreshRequest(target.refreshToken)).body<TokenPairResponse>()
        assertEquals(HttpStatusCode.OK,c.get("/v1/e2ee/conversations/${s.group}/status?deviceId=$device"){bearerAuth(rotated.accessToken)}.status)
        assertEquals(HttpStatusCode.OK,c.postAs(s.a,"/v1/e2ee/devices/$device/revoke",E2eeBootstrap(s.ad.toString())).status)
        for(token in listOf(target,rotated)) {
            assertEquals(HttpStatusCode.Unauthorized,c.get("/v1/users/me"){bearerAuth(token.accessToken)}.status)
            assertEquals(HttpStatusCode.Unauthorized,c.postAs(token,"/v1/auth/refresh",com.mango.backend.auth.RefreshRequest(token.refreshToken)).status)
        }
        assertEquals(HttpStatusCode.OK,c.get("/v1/users/me"){bearerAuth(s.a.accessToken)}.status)
    }

    @Test fun `revoking an old login session also revokes its cryptographic device and refreshed session`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c)
        val ownerSession=c.postAs(s.a,"/v1/auth/login",com.mango.backend.auth.LoginRequest("e2ee-a@example.com","ТестовыйПароль-2026")).body<TokenPairResponse>()
        val oldId=c.get("/v1/auth/sessions"){bearerAuth(s.a.accessToken)}.body<List<com.mango.backend.auth.SessionResponse>>().single {it.isCurrent}.id
        val refreshed=c.postAs(s.a,"/v1/auth/refresh",com.mango.backend.auth.RefreshRequest(s.a.refreshToken)).body<TokenPairResponse>()
        assertEquals(HttpStatusCode.NoContent,c.delete("/v1/auth/sessions/$oldId"){bearerAuth(ownerSession.accessToken)}.status)
        for(token in listOf(s.a,refreshed)) assertEquals(HttpStatusCode.Unauthorized,c.get("/v1/users/me"){bearerAuth(token.accessToken)}.status)
        assertTrue(c.get("/v1/e2ee/devices"){bearerAuth(ownerSession.accessToken)}.body<E2eeAccountDevices>().items.single {it.deviceId==s.ad.toString()}.revoked)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.b,"/v1/e2ee/conversations/${s.group}/events",E2eeRelayRequest(s.bd.toString(),"after-session-revoke",1,"MESSAGE",wire(2))).status)
    }
    @Test fun `legacy snapshot is complete ordered checksummed and restricted without deleting originals`()=withApp(e2eeStaging=true) {c ->
        val a=c.newUser("legacy-a@example.com","legacy_a");val b=c.newUser("legacy-b@example.com","legacy_b")
        val owner=c.me(a).id
        val group=c.postAs(a,"/v1/conversations",CreateConversationRequest(type="DIRECT",memberIds=listOf(c.me(b).id))).body<ConversationDto>().id
        val first=c.postAs(a,"/v1/conversations/$group/messages",SendMessageRequest(clientMsgId="old-first",body="original text")).body<MessageDto>()
        val second=c.postAs(a,"/v1/conversations/$group/messages",SendMessageRequest(clientMsgId="old-reply",body="reply",replyToId=first.id)).body<MessageDto>()
        val file=UUID.randomUUID();val checksum="ab".repeat(32)
        postgres.createConnection("").use {db->
            db.update("UPDATE messages SET body='edited text',edited_at=now() WHERE id=?",first.id)
            db.update("UPDATE messages SET type='FILE' WHERE id=?",second.id)
            db.update("INSERT INTO attachments(id,owner_id,conversation_id,message_id,storage_key,mime_type,size_bytes,file_name,checksum_sha256,scan_status,uploaded_at) VALUES (?,?,?,?,?,'text/plain',7,'fixture.txt',?,'CLEAN',now())",file,owner,group,second.id,"synthetic-legacy-$file",checksum)
            db.update("INSERT INTO message_reactions(message_id,user_id,emoji) VALUES (?,?,'like')",first.id,owner)
            if(!db.autoCommit)db.commit()
        }
        val dev=UUID.randomUUID()
        c.postAs(a,"/v1/e2ee/devices",E2eeDeviceRequest(dev.toString(),b64.encodeToString(ByteArray(32){5})))
        c.postAs(a,"/v1/e2ee/conversations/$group/bootstrap",E2eeBootstrap(dev.toString()))
        val url="/v1/e2ee/conversations/$group/legacy-snapshot?deviceId=$dev"
        val source=c.get(url){bearerAuth(a.accessToken)}.body<E2eeLegacySnapshot>()
        assertEquals(2,source.messages);assertEquals(1,source.files)
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(source.content.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
        assertEquals(digest,source.sha256)
        val data=ApiJson.parseToJsonElement(source.content).jsonObject;val messages=data.getValue("messages").jsonArray
        assertEquals(listOf(first.id.toString(),second.id.toString()),messages.map {it.jsonObject.getValue("id").jsonPrimitive.content})
        assertEquals("edited text",messages[0].jsonObject.getValue("body").jsonPrimitive.content)
        assertEquals(1,messages[0].jsonObject.getValue("reactions").jsonArray.size)
        assertEquals(first.id.toString(),messages[1].jsonObject.getValue("replyTo").jsonObject.getValue("messageId").jsonPrimitive.content)
        assertEquals(checksum,data.getValue("attachmentHashes").jsonObject.getValue(file.toString()).jsonPrimitive.content)
        assertEquals(source,c.get(url){bearerAuth(a.accessToken)}.body<E2eeLegacySnapshot>())
        assertEquals(HttpStatusCode.Forbidden,c.get(url){bearerAuth(b.accessToken)}.status)
        // Missing checksum must fail, not silently omit the file or declare success.
        postgres.createConnection("").use {db->db.update("UPDATE attachments SET checksum_sha256=NULL WHERE id=?",file);if(!db.autoCommit)db.commit()}
        assertEquals(HttpStatusCode.Conflict,c.get(url){bearerAuth(a.accessToken)}.status)
        val originals=c.get("/v1/conversations/$group/messages"){bearerAuth(a.accessToken)}.body<MessagesResponse>()
        assertEquals(2,originals.items.size);assertEquals(1,originals.items.sumOf {it.attachments.size})
    }
    @Test fun `global revocation freezes every affected group until MLS rotation and cannot be undone`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c);val target=UUID.randomUUID();val key=b64.encodeToString(ByteArray(32){7})
        val targetSession=c.postAs(s.a,"/v1/auth/login",com.mango.backend.auth.LoginRequest("e2ee-a@example.com","ТестовыйПароль-2026")).body<TokenPairResponse>()
        assertEquals(HttpStatusCode.OK,c.postAs(targetSession,"/v1/e2ee/devices",E2eeDeviceRequest(target.toString(),key)).status)
        val second=c.postAs(s.a,"/v1/conversations",CreateConversationRequest(type="GROUP",title="Second protected chat",memberIds=listOf(c.me(s.b).id))).body<ConversationDto>().id
        c.postAs(s.a,"/v1/e2ee/conversations/$second/bootstrap",E2eeBootstrap(s.ad.toString()))
        for((group,epoch) in listOf(s.group to 1L,second to 0L)) {
            assertEquals(HttpStatusCode.OK,c.postAs(s.a,"/v1/e2ee/conversations/$group/events",E2eeRelayRequest(s.ad.toString(),"add-target",epoch,"COMMIT",wire(1),wire(3),listOf(s.ad.toString(),s.bd.toString(),target.toString()))).status)
        }
        val path="/v1/e2ee/devices/$target/revoke"
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.b,path,E2eeBootstrap(s.bd.toString())).status)
        assertEquals(HttpStatusCode.BadRequest,c.postAs(targetSession,path,E2eeBootstrap(target.toString())).status)
        val first=c.postAs(s.a,path,E2eeBootstrap(s.ad.toString())).body<E2eeRevocation>()
        val retry=c.postAs(s.a,path,E2eeBootstrap(s.ad.toString())).body<E2eeRevocation>()
        assertEquals(first,retry);assertEquals(setOf(s.group.toString(),second.toString()),first.pendingGroups.toSet())
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,"/v1/e2ee/devices",E2eeDeviceRequest(target.toString(),key)).status)
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.a,"/v1/e2ee/devices/$target/packages",E2eePackageRequest(UUID.randomUUID().toString(),wire(3))).status)
        for((group,epoch) in listOf(s.group to 2L,second to 1L)) {
            val events="/v1/e2ee/conversations/$group/events"
            assertEquals(HttpStatusCode.Conflict,c.postAs(s.b,events,E2eeRelayRequest(s.bd.toString(),"blocked",epoch,"MESSAGE",wire(2))).status)
            assertEquals(HttpStatusCode.Forbidden,c.postAs(s.a,events,E2eeRelayRequest(target.toString(),"revoked",epoch,"MESSAGE",wire(2))).status)
            assertEquals(HttpStatusCode.Forbidden,c.get("$events?deviceId=$target"){bearerAuth(s.a.accessToken)}.status)
            val status=c.get("/v1/e2ee/conversations/$group/status?deviceId=${s.ad}"){bearerAuth(s.a.accessToken)}.body<E2eeStatus>()
            assertEquals(listOf(target.toString()),status.revokedDeviceIds)
            assertEquals(HttpStatusCode.OK,c.postAs(s.a,events,E2eeRelayRequest(s.ad.toString(),"rotate",epoch,"COMMIT",wire(1,3),members=listOf(s.ad.toString(),s.bd.toString()))).status)
            assertEquals(HttpStatusCode.OK,c.postAs(s.b,events,E2eeRelayRequest(s.bd.toString(),"resumed",epoch+1,"MESSAGE",wire(2))).status)
        }
        val device=c.get("/v1/e2ee/devices"){bearerAuth(s.a.accessToken)}.body<E2eeAccountDevices>().items.single {it.deviceId==target.toString()}
        assertTrue(device.revoked);assertTrue(device.pendingGroups.isEmpty())
        assertFalse(c.get("/v1/e2ee/devices"){bearerAuth(s.b.accessToken)}.body<E2eeAccountDevices>().items.any {it.deviceId==target.toString()})
    }
    @BeforeEach fun cleanup()=resetDatabase()
    private val b64=Base64.getEncoder()
    private fun wire(kind:Int, marker:Int=0)=b64.encodeToString(byteArrayOf(0,1,0,kind.toByte(),1,2,3,marker.toByte()))
    private suspend fun HttpClient.me(t:TokenPairResponse)=get("/v1/users/me"){bearerAuth(t.accessToken)}.body<CurrentUserResponse>()
    private val signingKeys=mutableMapOf<String,java.security.KeyPair>()
    private suspend fun HttpClient.signed(t:TokenPairResponse,value:E2eeDeviceRequest):E2eeDeviceRequest {
        val challenge=get("/v1/e2ee/session-challenge"){bearerAuth(t.accessToken)}.body<E2eeSessionChallenge>()
        val key=signingKeys.getOrPut(value.signingKey){java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair()}
        val signature=java.security.Signature.getInstance("Ed25519").run {
            initSign(key.private)
            update("mango-e2ee-session-v1\n${me(t).id}\n${challenge.sessionId}\n${value.deviceId}\n${challenge.challenge}".toByteArray())
            b64.encodeToString(sign())
        }
        return value.copy(signingKey=b64.encodeToString(key.public.encoded.takeLast(32).toByteArray()),sessionId=challenge.sessionId,challenge=challenge.challenge,signature=signature)
    }
    private suspend inline fun <reified T:Any> HttpClient.postAs(t:TokenPairResponse,path:String,value:T):HttpResponse {
        if(path=="/v1/e2ee/devices" && value is E2eeDeviceRequest) {
            val proof=signed(t,value)
            return post(path){bearerAuth(t.accessToken);contentType(ContentType.Application.Json);setBody(proof)}
        }
        return post(path){bearerAuth(t.accessToken);contentType(ContentType.Application.Json);setBody(value)}
    }
    private data class Setup(val a:TokenPairResponse,val b:TokenPairResponse,val outsider:TokenPairResponse,val ad:UUID,val bd:UUID,val group:UUID)
    private suspend fun setup(c:HttpClient):Setup {
        val a=c.newUser("e2ee-a@example.com","e2ee_a");val b=c.newUser("e2ee-b@example.com","e2ee_b");val outsider=c.newUser("e2ee-x@example.com","e2ee_x")
        val group=c.postAs(a,"/v1/conversations",CreateConversationRequest(type="GROUP",title="E2EE test",memberIds=listOf(c.me(b).id))).body<ConversationDto>().id
        val ad=UUID.randomUUID();val bd=UUID.randomUUID()
        assertEquals(HttpStatusCode.OK,c.postAs(a,"/v1/e2ee/devices",E2eeDeviceRequest(ad.toString(),b64.encodeToString(ByteArray(32){1}))).status)
        assertEquals(HttpStatusCode.OK,c.postAs(b,"/v1/e2ee/devices",E2eeDeviceRequest(bd.toString(),b64.encodeToString(ByteArray(32){2}))).status)
        assertEquals(HttpStatusCode.OK,c.postAs(a,"/v1/e2ee/conversations/$group/bootstrap",E2eeBootstrap(ad.toString())).status)
        val commit=E2eeRelayRequest(ad.toString(),"initial-members",0,"COMMIT",wire(1),wire(3),listOf(ad.toString(),bd.toString()))
        assertEquals(HttpStatusCode.OK,c.postAs(a,"/v1/e2ee/conversations/$group/events",commit).status)
        return Setup(a,b,outsider,ad,bd,group)
    }
    @Test fun `staging endpoints are absent by default`()=withApp {c ->
        val a=c.newUser("e2ee-a@example.com","e2ee_a")
        assertEquals(HttpStatusCode.NotFound,c.post("/v1/e2ee/devices"){bearerAuth(a.accessToken);contentType(ContentType.Application.Json);setBody(E2eeDeviceRequest(UUID.randomUUID().toString(),b64.encodeToString(ByteArray(32))))}.status)
    }
    @Test fun `delivery is ordered idempotent and inaccessible to foreign accounts or devices`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c);val path="/v1/e2ee/conversations/${s.group}/events"
        val request=E2eeRelayRequest(s.ad.toString(),"send-1",1,"MESSAGE",wire(2))
        val receipts=coroutineScope {List(3){async {c.postAs(s.a,path,request).body<E2eeReceipt>()}}.awaitAll()}
        assertEquals(1,receipts.distinct().size);assertEquals(2L,receipts[0].sequence)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,path,request.copy(ciphertext=wire(2,9))).status)
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.outsider,path,request).status)
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.b,path,request.copy(operationId="forged")).status)
        val events=c.get("$path?deviceId=${s.bd}"){bearerAuth(s.b.accessToken)}.body<E2eeDeliveries>().items
        assertEquals(listOf("WELCOME","MESSAGE"),events.map {it.kind});assertEquals(wire(2),events.last().ciphertext)
        val after=c.get("$path?deviceId=${s.bd}&after=1"){bearerAuth(s.b.accessToken)}.body<E2eeDeliveries>()
        assertEquals(1,after.items.size)
        assertEquals(HttpStatusCode.Forbidden,c.get("$path?deviceId=${s.bd}"){bearerAuth(s.outsider.accessToken)}.status)
        assertEquals(HttpStatusCode.Forbidden,c.get("$path?deviceId=${s.ad}"){bearerAuth(s.b.accessToken)}.status)
    }
    @Test fun `epoch changes exclude removed devices and reject stale sends and nonadmin commits`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c);val path="/v1/e2ee/conversations/${s.group}/events"
        val removal=E2eeRelayRequest(s.ad.toString(),"remove-b",1,"COMMIT",wire(1,4),members=listOf(s.ad.toString()))
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.b,path,removal.copy(deviceId=s.bd.toString(),members=listOf(s.bd.toString()))).status)
        assertEquals(2L,c.postAs(s.a,path,removal).body<E2eeReceipt>().epoch)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,path,E2eeRelayRequest(s.ad.toString(),"stale",1,"MESSAGE",wire(2))).status)
        assertEquals(HttpStatusCode.Forbidden,c.get("$path?deviceId=${s.bd}"){bearerAuth(s.b.accessToken)}.status)
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.b,path,E2eeRelayRequest(s.bd.toString(),"removed",2,"MESSAGE",wire(2))).status)
        assertEquals(HttpStatusCode.OK,c.postAs(s.a,path,E2eeRelayRequest(s.ad.toString(),"current",2,"MESSAGE",wire(2))).status)
    }
    @Test fun `encryption activation rejects legacy text and key replacement`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,"/v1/conversations/${s.group}/messages",SendMessageRequest(clientMsgId="plain",body="must not persist")).status)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,"/v1/attachments/upload-ticket",com.mango.backend.storage.UploadTicketRequest(UUID.randomUUID(),s.group,"image/png",32,"0".repeat(64),"private.png")).status)
        assertEquals(HttpStatusCode.BadRequest,c.postAs(s.a,"/v1/e2ee/conversations/${s.group}/events",E2eeRelayRequest(s.ad.toString(),"bad",1,"MESSAGE",b64.encodeToString("plaintext".toByteArray()))).status)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,"/v1/e2ee/devices",E2eeDeviceRequest(s.ad.toString(),b64.encodeToString(ByteArray(32){3}))).status)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.outsider,"/v1/e2ee/devices",E2eeDeviceRequest(s.ad.toString(),b64.encodeToString(ByteArray(32){1}))).status)
        postgres.createConnection("").use {db -> db.prepareStatement("SELECT count(*) FROM messages WHERE conversation_id=?").use {it.setObject(1,s.group);it.executeQuery().use {r->assertTrue(r.next());assertEquals(0,r.getInt(1))}}}
    }
    @Test fun `key packages are single use and device lists require chat membership`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c);val root="/v1/e2ee/conversations/${s.group}"
        val packageId=UUID.randomUUID().toString();val pkg=E2eePackageRequest(packageId,b64.encodeToString(ByteArray(48){8}))
        assertEquals(HttpStatusCode.OK,c.postAs(s.b,"/v1/e2ee/devices/${s.bd}/packages",pkg).status)
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.a,"/v1/e2ee/devices/${s.bd}/packages",pkg).status)
        val first=c.postAs(s.a,"$root/packages/${s.bd}/claim?deviceId=${s.ad}",E2eeBootstrap(s.ad.toString()))
        assertEquals(packageId,first.body<E2eePackageDto>().id)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,"$root/packages/${s.bd}/claim?deviceId=${s.ad}",E2eeBootstrap(s.ad.toString())).status)
        assertEquals(HttpStatusCode.Forbidden,c.get("$root/devices"){bearerAuth(s.outsider.accessToken)}.status)
    }
    @Test fun `opaque attachments preserve bytes enforce ACL and reject ID reuse`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c);val id=UUID.randomUUID();val path="/v1/e2ee/conversations/${s.group}/blobs/$id"
        val blob=b64.encodeToString(ByteArray(137){(it*7).toByte()})
        suspend fun upload(t:TokenPairResponse, value:String)=c.put(path){bearerAuth(t.accessToken);contentType(ContentType.Application.Json);setBody(E2eeBlobRequest(s.ad.toString(),value))}
        val receipt=upload(s.a,blob).body<E2eeBlobDto>();assertEquals("",receipt.ciphertext)
        assertEquals(HttpStatusCode.OK,upload(s.a,blob).status)
        assertEquals(HttpStatusCode.Conflict,upload(s.a,b64.encodeToString(ByteArray(32))).status)
        val received=c.get("$path?deviceId=${s.bd}"){bearerAuth(s.b.accessToken)}.body<E2eeBlobDto>()
        assertEquals(blob,received.ciphertext);assertEquals(receipt.sha256,received.sha256)
        assertEquals(HttpStatusCode.Forbidden,c.get("$path?deviceId=${s.bd}"){bearerAuth(s.outsider.accessToken)}.status)
    }
    @Test fun `key claim retries use one package and consumed publication reports unavailable`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c);val operation=UUID.randomUUID()
        val pkg=E2eePackageRequest(UUID.randomUUID().toString(),b64.encodeToString(ByteArray(48){9}))
        val publish="/v1/e2ee/devices/${s.bd}/packages"
        assertTrue(c.postAs(s.b,publish,pkg).body<E2eePackageDto>().available)
        val path="/v1/e2ee/conversations/${s.group}/packages/${s.bd}/claim?deviceId=${s.ad}&operationId=$operation"
        val receipts=coroutineScope {List(3){async {c.postAs(s.a,path,E2eeBootstrap(s.ad.toString())).body<E2eePackageDto>()}}.awaitAll()}
        assertEquals(1,receipts.distinct().size);assertEquals(pkg.id,receipts.first().id)
        assertFalse(c.postAs(s.b,publish,pkg).body<E2eePackageDto>().available)
        assertEquals(HttpStatusCode.Forbidden,c.postAs(s.outsider,path,E2eeBootstrap(s.ad.toString())).status)
        assertEquals(HttpStatusCode.Conflict,c.postAs(s.a,path.replace(operation.toString(),UUID.randomUUID().toString()),E2eeBootstrap(s.ad.toString())).status)
    }
    @Test fun `ordinary chat response and device status carry protection without exposing keys`()=withApp(e2eeStaging=true) {c ->
        val s=setup(c);val path="/v1/e2ee/conversations/${s.group}/status?deviceId=${s.bd}"
        val status=c.get(path){bearerAuth(s.b.accessToken)}.body<E2eeStatus>()
        assertTrue(status.active);assertTrue(status.included);assertEquals(1L,status.epoch)
        assertEquals(HttpStatusCode.Forbidden,c.get(path){bearerAuth(s.a.accessToken)}.status)
        assertEquals(HttpStatusCode.Forbidden,c.get(path){bearerAuth(s.outsider.accessToken)}.status)
        val chats=c.get("/v1/conversations"){bearerAuth(s.a.accessToken)}.body<ConversationsResponse>()
        assertTrue(chats.items.single {it.id==s.group}.e2eeRequired)
    }
}
