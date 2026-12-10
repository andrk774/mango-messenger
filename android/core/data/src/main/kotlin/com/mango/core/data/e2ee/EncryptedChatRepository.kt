package com.mango.core.data.e2ee

import androidx.room.withTransaction
import com.mango.core.database.MangoDatabase
import com.mango.core.database.entity.MessageEntity
import com.mango.core.database.entity.AttachmentEntity
import com.mango.core.database.e2ee.E2eeUpload
import com.mango.core.database.e2ee.E2eeHistory
import com.mango.core.data.attachment.AttachmentFileStore
import com.mango.core.data.mapper.senderEntity
import com.mango.core.data.session.AccountGuard
import com.mango.core.model.*
import com.mango.core.network.e2ee.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class SecureDevice(val accountId:String,val deviceId:String)
data class SecureDevices(val controller:String,val members:List<SecureDevice>,val recoveryControllers:List<String> = emptyList(),val canManage:Boolean = false)

@Singleton
class EncryptedChatRepository @Inject constructor(
    private val store:MlsLocalStore, private val relay:MlsRelaySession,
    private val remote:E2eeRemoteDataSource, private val database:MangoDatabase,
    private val accounts:AccountGuard,
    private val files:AttachmentFileStore, private val binding:E2eeSessionBinding,
) : EncryptedChatGateway {
    private val gate=Mutex()
    private val json=Json
    private fun JsonObject.str(key:String)=getValue(key).jsonPrimitive.content
    private fun args(vararg pairs:Pair<String,String>)=buildJsonObject {pairs.forEach {(k,v)->put(k,v)}}
    private suspend fun owner()=checkNotNull(database.userDao().currentUserId()) {"Войдите в аккаунт"}
    private suspend fun <T> network(account:String,block:suspend ()->T):T=checkNotNull(accounts.withVerifiedOwner {
        check(it==account) {"Аккаунт изменился"};binding.execute(account,block)
    }) {"Войдите в аккаунт"}
    override suspend fun required(group:String):Boolean {
        if(database.conversationDao().findById(group)?.e2eeRequired==true)return true
        val account=database.userDao().currentUserId() ?: return true
        return group in store.groups(account) || EncryptedHistory(store).records(account).any {it.str("group_id")==group}
    }
    suspend fun verificationCard():String {
        val account=owner();store.initialize(account)
        val value=store.apply(account,"identity",buildJsonObject {})
        return buildJsonObject {put("version",1);put("identity",value.getValue("identity"));put("fingerprint",value.getValue("fingerprint"))}.toString()
    }
    suspend fun confirmDevice(card:String,fingerprint:String) {
        val value=json.parseToJsonElement(card).jsonObject
        require(value["version"]?.jsonPrimitive?.int==1 && value.str("fingerprint")==fingerprint) {"Отпечаток устройства не совпадает"}
        store.apply(owner(),"trust_device",buildJsonObject {put("identity",value.getValue("identity"));put("confirmed_fingerprint",fingerprint)})
    }
    suspend fun enroll() { gate.withLock {enrollLocked(owner())} }
    private suspend fun enrollLocked(account:String):JsonObject {
        val identity=store.initialize(account);val device=identity.str("device_id")
        network(account){binding.bind(account)}
        var pkg=store.setting(account,"key-package")?.jsonObject
        repeat(3) {
            if(pkg==null) {
                val key=store.apply(account,"key_package",buildJsonObject {})
                pkg=args("id" to UUID.randomUUID().toString(),"keyPackage" to key.str("key_package"))
                store.setting(account,"key-package",pkg!!)
            }
            val current=pkg!!
            val published=network(account){remote.publish(device,E2eePackage(current.str("id"),current.str("keyPackage")))}
            check(published.id==current.str("id") && published.deviceId==device && published.keyPackage==current.str("keyPackage")) {"Неверный ответ регистрации ключа"}
            if(published.available)return identity
            pkg=null
        }
        error("Не удалось подготовить свободный пакет ключей")
    }
    suspend fun activate(group:String)=gate.withLock {
        val account=owner();val identity=enrollLocked(account);val device=identity.str("device_id")
        val devices=network(account){remote.devices(group)}
        val conversation=checkNotNull(database.conversationDao().findById(group))
        val expected=database.conversationDao().membersOf(group).map {it.userId}.toSet()
        check(expected.size==conversation.memberCount && expected.isNotEmpty()) {"Сначала обновите список участников чата"}
        check(devices.map {it.accountId}.toSet()==expected) {"Каждый участник должен настроить ключи своего устройства"}
        val trusted=store.trustedDevices(account)
        for(d in devices) {
            val known=trusted[d.deviceId]?.jsonObject
            check(known?.get("account_id")?.jsonPrimitive?.content==d.accountId && known["signing_key"]?.jsonPrimitive?.content==d.signingKey) {"Сначала сверьте ключи всех устройств участников"}
        }
        val status=network(account){remote.status(group,device)}
        if(status.active) {
            check(status.included) {"Администратор должен добавить это подтверждённое устройство"}
            relay.sync(account,listOf(group))
            return@withLock // Reconfiguration must not silently re-add revoked devices.
        } else if(group !in store.groups(account)) store.apply(account,"create",args("group_id" to group))
        val info=store.apply(account,"group_info",args("group_id" to group))
        val planName="enroll-"+group
        // A prepared commit is already durable; after interruption only resend it.
        if(info["commit_pending"]?.jsonPrimitive?.boolean!=true) {
            val existing=info.getValue("members").jsonArray.map {it.jsonObject.str("device_id")}.toSet()
            val missing=devices.filter {it.deviceId !in existing}
            if(missing.isNotEmpty()) {
                val plan=(store.setting(account,planName) as? JsonObject) ?: args("id" to UUID.randomUUID().toString()).also {store.setting(account,planName,it)}
                val packages=missing.map { target ->
                    network(account){remote.claim(group,target.deviceId,device,plan.str("id"))}.also {check(it.deviceId==target.deviceId)}.keyPackage
                }
                store.apply(account,"add",buildJsonObject {
                    put("group_id",group);put("key_packages",JsonArray(packages.map(::JsonPrimitive)))
                    put("expected_devices",JsonArray(missing.map {JsonPrimitive(it.deviceId)}))
                },outboxId=plan.str("id"))
            }
        }
        database.conversationDao().upsertFromServer(conversation.copy(e2eeRequired=true))
        network(account){remote.bootstrap(group,device)}
        relay.flush(account)
        store.setting(account,planName,JsonNull)
    }

    override suspend fun send(group:String,text:String,reply:String?):String=gate.withLock {
        val account=owner();check(group in store.groups(account)) {"Подтвердите устройство в настройках защиты чата"}
        require(text.isNotBlank()&&text.length<=16000) {"Сообщение должно содержать от 1 до 16000 символов"}
        val operation=UUID.randomUUID().toString()
        val envelope=buildJsonObject {
            put("version",1);put("id",operation);put("kind","text");put("body",text)
            put("replyToId",reply?.let(::JsonPrimitive)?:JsonNull);put("createdAt",Instant.now().toString())
        }
        store.apply(account,"send",args("group_id" to group,"plaintext" to Base64.getEncoder().encodeToString(envelope.toString().toByteArray())),outboxId=operation)
        project(account,group)
        operation
    }
    override suspend fun sync(group:String):Int=gate.withLock {
        val account=owner();val identity=store.existingIdentity(account)
        // Restored history remains readable when the new device is not yet
        // enrolled, or while offline. It does not grant permission to send.
        project(account,group)
        val status=network(account){remote.status(group,identity.str("device_id"))}
        check(status.active) {"Сервер не подтверждает защиту чата; открытая отправка запрещена"}
        check(status.included) {"Администратор должен добавить подтверждённое устройство"}
        flushUploads(account,group)
        relay.sync(account,listOf(group));project(account,group)
    }
    suspend fun syncKnownGroups() {
        val account = owner()
        for (group in store.groups(account)) sync(group)
    }
    suspend fun exportHistory():HistoryArchive=gate.withLock {
        val account=owner();val device=store.existingIdentity(account).str("device_id")
        EncryptedHistory(store).export(account) {group,id->network(account){remote.download(group,id,device)}.also {check(it.id==id)}.ciphertext}
    }
    suspend fun restoreHistory(text:String,key:String):Int=gate.withLock {
        val account=owner();store.initialize(account)
        val count=EncryptedHistory(store).restore(account,text,key)
        for(group in EncryptedHistory(store).records(account).map {it.str("group_id")}.distinct())project(account,group)
        count
    }
    suspend fun restoredHistory():List<RecoveredMessage> = EncryptedHistory(store).messages(owner())
    suspend fun migrateLegacyHistory(group:String):LegacyImportResult=gate.withLock {
        val account=owner();val device=store.existingIdentity(account).str("device_id")
        val result=LegacyPages(store).migrate(account,group,
            fetch={after,revision->network(account){remote.legacyPage(group,device,after,revision)}},
            fetchFile={id,size->network(account){remote.legacyFile(id,size)}})
        project(account,group);result
    }
    suspend fun restoredAttachment(group:String,id:String):ByteArray=gate.withLock {
        val account=owner();val result=EncryptedHistory(store).attachment(account,group,id)
        try{check(owner()==account);result}catch(e:Exception){result.fill(0);throw e}
    }
    suspend fun groupDevices(group:String):SecureDevices {
        val info=store.apply(owner(),"group_info",args("group_id" to group))
        return SecureDevices(info.str("controller"),info.getValue("members").jsonArray.map {val d=it.jsonObject;SecureDevice(d.str("account_id"),d.str("device_id"))},
            info.getValue("recovery_controllers").jsonArray.map {it.jsonPrimitive.content},info.getValue("can_manage").jsonPrimitive.boolean)
    }
    suspend fun accountDevices():List<E2eeAccountDevice> {val account=owner();return network(account){remote.accountDevices()}}
    suspend fun revokeDevice(target:String):E2eeAccountDevice {
        require(EncryptedEnvelope.id(target))
        val account=owner();val device=store.existingIdentity(account).str("device_id")
        require(target!=device) {"Отзовите это устройство с другого устройства аккаунта"}
        val result=network(account){remote.revoke(target,device)}
        check(result.deviceId==target && result.revoked) {"Отзыв устройства не подтверждён"}
        for(group in result.pendingGroups) {
            if(group !in store.groups(account))continue
            if(!groupDevices(group).canManage)continue
            try {changeDevice(group,target,true)}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){ /* Keep durable intent; affected groups remain frozen. */ }
        }
        return network(account){remote.accountDevices()}.single {it.deviceId==target}.also {check(it.revoked)}
    }
    suspend fun finishRevocations(group:String) {
        val account=owner();val device=store.existingIdentity(account).str("device_id")
        val status=network(account){remote.status(group,device)}
        for(target in status.revokedDeviceIds)changeDevice(group,target,true)
    }
    suspend fun changeDevice(group:String,deviceId:String,remove:Boolean)=gate.withLock {
        require(EncryptedEnvelope.id(deviceId))
        val account=owner();val identity=store.existingIdentity(account);val device=identity.str("device_id")
        relay.flushMembership(account);relay.pull(account,group)
        val info=store.apply(account,"group_info",args("group_id" to group))
        check(info.getValue("can_manage").jsonPrimitive.boolean) {"Изменять устройства может управляющий защитой этого чата"}
        val contains=info.getValue("members").jsonArray.any {it.jsonObject.str("device_id")==deviceId}
        if(if(remove)!contains else contains)return@withLock
        require(deviceId!=device) {"Удалите это устройство с другого подтверждённого устройства"}
        val name=(if(remove)"remove-" else "add-")+group+"-"+deviceId
        val plan=(store.setting(account,name) as? JsonObject)?:args("id" to UUID.randomUUID().toString()).also {store.setting(account,name,it)}
        if(remove)store.apply(account,"remove",args("group_id" to group,"device_id" to deviceId),outboxId=plan.str("id"))
        else {
            val target=network(account){remote.devices(group)}.singleOrNull {it.deviceId==deviceId}
            val trusted=store.trustedDevices(account)[deviceId]?.jsonObject
            check(target!=null && trusted!=null && target.accountId==trusted.str("account_id") && target.signingKey==trusted.str("signing_key")) {"Сначала сверьте ключ этого устройства"}
            val pkg=network(account){remote.claim(group,deviceId,device,plan.str("id"))};check(pkg.deviceId==deviceId)
            store.apply(account,"add",buildJsonObject {put("group_id",group);put("key_packages",JsonArray(listOf(JsonPrimitive(pkg.keyPackage))));put("expected_devices",JsonArray(listOf(JsonPrimitive(deviceId))))},outboxId=plan.str("id"))
        }
        relay.flush(account);store.setting(account,name,JsonNull)
    }

    suspend fun setControllers(group:String,controller:String,backups:List<String>)=gate.withLock {
        require(EncryptedEnvelope.id(group) && EncryptedEnvelope.id(controller) && backups.size<=8 && backups.all(EncryptedEnvelope::id) && (backups+controller).distinct().size==backups.size+1)
        val account=owner()
        relay.flushMembership(account);relay.pull(account,group)
        val info=store.apply(account,"group_info",args("group_id" to group))
        check(info.getValue("can_manage").jsonPrimitive.boolean) {"Назначать управляющих может только действующий управляющий защитой"}
        val members=info.getValue("members").jsonArray.map {it.jsonObject.str("account_id")}
        val directory=network(account){remote.devices(group)}
        for(target in backups+controller)check(target in members && directory.any {it.accountId==target && it.canManage}) {"Управляющий должен быть участником защищённого чата с правами администратора"}
        val policy=buildJsonObject {put("version",2);put("controller",controller);if(backups.isNotEmpty())put("recovery_controllers",JsonArray(backups.sorted().map(::JsonPrimitive)))}
        if(info["policy"]==policy)return@withLock
        val operation=UUID.randomUUID().toString()
        store.apply(account,"set_controllers",buildJsonObject {put("group_id",group);put("expected_policy",info.getValue("policy"));put("policy",policy)},outboxId=operation)
        relay.flushMembership(account)
        val saved=store.history(account,group).single {it.messageId==operation}
        check(json.parseToJsonElement(saved.content).jsonObject["policy_conflict"]?.jsonPrimitive?.boolean!=true) {"Другой управляющий уже изменил права. Обновите список и повторите выбор"}
    }

    override suspend fun sendAttachment(group:String,uri:android.net.Uri,caption:String?):String = sendAttachments(group,listOf(uri),caption)
    override suspend fun sendAttachments(group:String,uris:List<android.net.Uri>,caption:String?):String=gate.withLock {
        require(uris.size in 1..20) { "Выберите от 1 до 20 вложений" }
        val account=owner();check(group in store.groups(account)) {"Сначала настройте защищённый чат"}
        val body=caption?.trim().orEmpty();require(body.length<=16000)
        val operation=UUID.randomUUID().toString()
        val descriptors=mutableListOf<JsonObject>()
        val blobs=mutableListOf<JsonObject>()
        for(uri in uris) {
        val blobId=UUID.randomUUID().toString()
        val imported=files.import(uri,blobId,EncryptedEnvelope.MAX_ATTACHMENT_BYTES.toLong())
        try {
            val bytes=imported.file.readBytes()
            val encrypted=try { store.stateless("attachment_encrypt",args("group_id" to group,"attachment_id" to blobId,"plaintext" to EncryptedEnvelope.encode(bytes))) }
                finally { bytes.fill(0) }
            val descriptor=buildJsonObject {
                put("id",blobId);put("fileName",imported.fileName);put("mimeType",imported.mimeType);put("sizeBytes",imported.sizeBytes)
                put("contentHash",imported.sha256);put("cipherHash",EncryptedEnvelope.digest(EncryptedEnvelope.decode(encrypted.str("ciphertext"))))
                put("key",encrypted.getValue("key"));put("nonce",encrypted.getValue("nonce"))
                imported.width?.let {put("width",it)};imported.height?.let {put("height",it)};imported.durationMs?.let {put("durationMs",it)}
            }
            descriptors.add(descriptor)
            blobs.add(args("id" to blobId,"ciphertext" to encrypted.str("ciphertext")))
        } finally { imported.file.delete() }
        }
            val message=EncryptedEnvelope.validate(buildJsonObject {
                put("version",1);put("id",operation);put("kind","media");put("body",body);put("replyToId",JsonNull)
                put("createdAt",Instant.now().toString());put("attachments",JsonArray(descriptors))
            })
            val plan=buildJsonObject {put("message",message);put("blobs",JsonArray(blobs)) }
            // SQLCipher persists file ciphertext and its secret descriptor before HTTP.
            store.stageUpload(E2eeUpload(account,operation,group,plan.toString(),System.currentTimeMillis()))
            project(account,group);operation
    }
    private suspend fun flushUploads(account:String,group:String) {
        val identity=store.existingIdentity(account)
        for(row in store.uploads(account).filter {it.groupId==group}) {
            val plan=json.parseToJsonElement(row.content).jsonObject
            val message=EncryptedEnvelope.validate(plan.getValue("message").jsonObject)
            for(blob in plan.getValue("blobs").jsonArray.map {it.jsonObject}) {
                val descriptor=EncryptedEnvelope.attachments(message).single {it.str("id")==blob.str("id")}
                val response=network(account){remote.upload(group,blob.str("id"),identity.str("device_id"),blob.str("ciphertext"))}
                check(response.id==blob.str("id") && response.sha256==descriptor.str("cipherHash")) {"Сервер не подтвердил целостность вложения"}
            }
            store.apply(account,"send",args("group_id" to group,"plaintext" to EncryptedEnvelope.encode(message.toString().toByteArray())),outboxId=row.operationId)
            // If process death occurs here, both PUT and MLS apply repeat idempotently.
            store.finishUpload(account,row.operationId)
        }
    }
    override suspend fun attachment(group:String,id:String):java.io.File=gate.withLock {
        if(id.startsWith("e2ee-archive-")) {
            val account=owner();val blob=id.removePrefix("e2ee-archive-");require(EncryptedEnvelope.id(blob))
            val history=EncryptedHistory(store)
            val ref=checkNotNull(RecoveryPayload.references(JsonArray(history.records(account)))["$group:$blob"])
            val bytes=history.attachment(account,group,blob)
            try{return@withLock network(account){files.downloadTarget(id,ref.second.str("fileName")).also {it.writeBytes(bytes)}}}
            finally{bytes.fill(0)}
        }
        val account=owner();val blobId=id.removePrefix("e2ee-");require(EncryptedEnvelope.id(blobId))
        val saved=checkNotNull(store.setting(account,"attachment-$blobId")) {"Ключ вложения отсутствует"}.jsonObject
        check(saved.str("groupId")==group) {"Вложение относится к другому чату"}
        val descriptor=EncryptedEnvelope.attachment(saved.getValue("descriptor").jsonObject)
        val identity=store.existingIdentity(account)
        val staged=store.uploads(account).filter {it.groupId==group}.asSequence()
            .flatMap {json.parseToJsonElement(it.content).jsonObject.getValue("blobs").jsonArray.asSequence()}
            .map {it.jsonObject}.firstOrNull {it.str("id")==blobId}
        val cipher=staged?.str("ciphertext") ?: network(account){remote.download(group,blobId,identity.str("device_id"))}.let {
            check(it.id==blobId && it.sha256==descriptor.str("cipherHash"));it.ciphertext
        }
        require(cipher.length<=11_184_840)
        val bytes=EncryptedEnvelope.decode(cipher)
        check(bytes.size.toLong()==descriptor.getValue("sizeBytes").jsonPrimitive.long+16 && EncryptedEnvelope.digest(bytes)==descriptor.str("cipherHash")) {"Вложение повреждено"}
        val result=store.stateless("attachment_decrypt",args("group_id" to group,"attachment_id" to blobId,"key" to descriptor.str("key"),"nonce" to descriptor.str("nonce"),"ciphertext" to cipher))
        val plain=EncryptedEnvelope.decode(result.str("plaintext"))
        try {
            check(plain.size.toLong()==descriptor.getValue("sizeBytes").jsonPrimitive.long && EncryptedEnvelope.digest(plain)==descriptor.str("contentHash")) {"Проверка вложения не прошла"}
            // The lease spans the write: logout must not clear the cache and then
            // allow this suspended download to recreate a former owner's plaintext.
            network(account) {
                files.downloadTarget("e2ee-$blobId",descriptor.str("fileName")).also {it.writeBytes(plain)}
            }
        } finally {plain.fill(0)}
    }

    private suspend fun project(account:String,group:String):Int = EncryptedHistoryProjection(store,database).project(account,group)
}
