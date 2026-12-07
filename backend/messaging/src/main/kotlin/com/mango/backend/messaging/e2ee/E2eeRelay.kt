package com.mango.backend.messaging.e2ee

import com.mango.backend.common.*
import com.mango.backend.messaging.MessagingRepository
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.sql.Connection
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** Opaque delivery service. Crypto authenticity/trust is verified by clients, never inferred from these rows.
 * The staging routes are disabled by default until migration and both clients are accepted.
 */
class E2eeRelay(private val database: Database, private val limiter: RateLimiter) {
    private val chats = MessagingRepository()
    suspend fun sessionChallenge(user:UUID,session:UUID):E2eeSessionChallenge {
        rate(user)
        return database.transaction { E2eeSessionProof.challenge(it,user,session) }
    }
    suspend fun requireSessionDevice(user:UUID,session:UUID,device:UUID) = database.readOnly {c ->
        if(!c.accountSessionAllowed(user,session))throw AppException.Unauthorized()
        val bound=c.queryOne("SELECT e2ee_device_id FROM sessions WHERE id=? AND user_id=?",session,user){it.getObject(1,UUID::class.java)}
        if(bound==null)throw AppException.Forbidden("Подключите ключ этого устройства к текущему сеансу", "E2EE_SESSION_BINDING_REQUIRED")
        if(bound!=device)throw AppException.Forbidden("Этот сеанс принадлежит другому ключу устройства")
    }
    suspend fun status(user:UUID,group:UUID,dev:UUID):E2eeStatus = database.readOnly { c ->
        member(c,group,user);device(c,user,dev)
        val epoch=c.queryOne("SELECT epoch FROM e2ee_groups WHERE conversation_id=?",group){it.getLong("epoch")}
        val included=c.queryOne("SELECT device_id FROM e2ee_group_devices WHERE conversation_id=? AND device_id=?",group,dev){it.uuid("device_id")}!=null
        E2eeStatus(epoch!=null,included,epoch,revokedMembers(c,group).map(UUID::toString))
    }
    // Normal writes share this gate and still run concurrently. Revocation takes
    // it exclusively so a bootstrap/delivery cannot race the global freeze.
    private fun mutationGate(c:Connection,exclusive:Boolean=false) {
        val function=if(exclusive)"pg_advisory_xact_lock" else "pg_advisory_xact_lock_shared"
        c.queryOne("SELECT $function(681691868129324)"){true}
    }
    private fun revokedMembers(c:Connection,group:UUID):Set<UUID> = c.query(
        "SELECT g.device_id FROM e2ee_group_devices g JOIN e2ee_devices d ON d.id=g.device_id WHERE g.conversation_id=? AND d.revoked_at IS NOT NULL",group
    ){it.uuid("device_id")}.toSet()
    private fun pendingGroups(c:Connection,dev:UUID):List<String> = c.query(
        "SELECT conversation_id FROM e2ee_group_devices WHERE device_id=? ORDER BY conversation_id",dev
    ){it.uuid("conversation_id").toString()}
    suspend fun accountDevices(user:UUID):E2eeAccountDevices=database.readOnly {c->
        E2eeAccountDevices(c.query("SELECT id,signing_key,revoked_at FROM e2ee_devices WHERE user_id=? ORDER BY created_at,id",user){
            Triple(it.uuid("id"),it.getString("signing_key"),it.getTimestamp("revoked_at")!=null)
        }.map {(id,key,revoked)->E2eeAccountDevice(id.toString(),key,revoked,if(revoked)pendingGroups(c,id) else emptyList())})
    }
    suspend fun revoke(user:UUID,actor:UUID,target:UUID):E2eeRevocation {
        if(actor==target)throw AppException.BadRequest("Отзовите устройство с другого устройства своего аккаунта")
        rate(user)
        return database.transaction {c->
            mutationGate(c,true);device(c,user,actor)
            c.queryOne("SELECT id FROM users WHERE id=? FOR UPDATE",user){true}
            val owner=c.queryOne("SELECT user_id FROM e2ee_devices WHERE id=? FOR UPDATE",target){it.uuid("user_id")}
            if(owner!=user)throw AppException.Forbidden("Можно отозвать только своё устройство")
            c.revokeE2eeDevice(user,target,java.time.Instant.now())
            // Keep membership rows: deleting them would hide the need for an MLS
            // key rotation. MESSAGE stays blocked until clients remove the key.
            E2eeRevocation(target.toString(),true,pendingGroups(c,target))
        }
    }
    /** Authorized, bounded snapshot of the legacy data already readable by this
     * account. No extra plaintext copy is persisted and no originals are deleted.
     * Repeatable-read also covers attachments/reactions fetched by the repository. */
    suspend fun legacySnapshot(user:UUID,group:UUID,dev:UUID):E2eeLegacySnapshot=database.readOnly {c->
        c.transactionIsolation=Connection.TRANSACTION_REPEATABLE_READ
        participant(c,group,user,dev)
        val rows=mutableListOf<JsonElement>();val hashes=linkedMapOf<String,String>()
        var cursor=0L;var size=0
        while(true) {
            val page=chats.history(c,group,null,cursor,100)
            if(page.isEmpty())break
            for(message in page) {
                val encoded=ApiJson.encodeToString(message)
                size+=encoded.toByteArray(Charsets.UTF_8).size
                if(size>8*1024*1024 || rows.size>=100_000)throw AppException.PayloadTooLarge("История превышает предел одного переноса. Исходники сохранены")
                rows+=ApiJson.parseToJsonElement(encoded)
                for(file in message.attachments) {
                    val digest=c.queryOne("SELECT checksum_sha256 FROM attachments WHERE id=? AND conversation_id=? AND scan_status='CLEAN' AND deleted_at IS NULL",file.id,group){it.getString("checksum_sha256")}
                        ?: throw AppException.Conflict("Не все вложения доступны. Неполная копия не создана")
                    hashes[file.id.toString()]=digest
                }
                cursor=message.seq
            }
        }
        val content=buildJsonObject {
            put("version",1);put("accountId",user.toString());put("groupId",group.toString())
            put("messages",JsonArray(rows));put("attachmentHashes",buildJsonObject {hashes.forEach {(id,hash)->put(id,hash)}})
        }.toString()
        E2eeLegacySnapshot(content,hash(content.toByteArray(Charsets.UTF_8)),rows.size,hashes.size)
    }
    /** Keyset pagination; a concurrent edit invalidates the revision, never mixes pages.
     * No plaintext migration copy is stored. The old whole-snapshot endpoint remains
     * available for older clients until both new clients are released together. */
    suspend fun legacyPage(user:UUID,group:UUID,dev:UUID,after:Long,expected:Long?):E2eeLegacySnapshot=database.readOnly {c->
        if(after<0 || expected?.let {it<0}==true || (after>0 && expected==null))throw AppException.BadRequest("Некорректная позиция переноса")
        c.transactionIsolation=Connection.TRANSACTION_REPEATABLE_READ
        participant(c,group,user,dev)
        val revision=c.queryOne("SELECT revision FROM e2ee_legacy_revisions WHERE conversation_id=?",group){it.getLong(1)}?:0L
        if(expected!=null && expected!=revision)throw AppException.Conflict("История изменилась. Сохранённые части остаются на устройстве; начните сверку заново.")
        val total=c.queryOne("SELECT count(*) FROM messages WHERE conversation_id=?",group){it.getLong(1)}?:0L
        if(total>100_000)throw AppException.PayloadTooLarge("В одном чате поддерживается перенос до 100000 сообщений. Исходники сохранены")
        val page=chats.history(c,group,null,after,101)
        val rows=mutableListOf<JsonElement>();val hashes=linkedMapOf<String,String>()
        var size=0;var cursor=after;var fileBytes=0L
        for(message in page.take(100)) {
            val encoded=ApiJson.encodeToString(message)
            val length=encoded.toByteArray(Charsets.UTF_8).size
            // Bound file buffers as well as text. A single message is indivisible;
            // the attachment count/size constraints still apply on each client.
            val nextFiles=message.attachments.filter {it.id.toString() !in hashes}.sumOf {it.sizeBytes}
            if(rows.isNotEmpty() && fileBytes+nextFiles>8L*1024*1024)break
            if(size+length>1024*1024) {
                if(rows.isEmpty())throw AppException.PayloadTooLarge("Одно сообщение превышает размер части истории")
                break
            }
            val fileHashes=message.attachments.associate {file->
                file.id.toString() to (c.queryOne("SELECT checksum_sha256 FROM attachments WHERE id=? AND conversation_id=? AND scan_status='CLEAN' AND deleted_at IS NULL",file.id,group){it.getString(1)}
                    ?: throw AppException.Conflict("Вложение недоступно. Часть истории не подтверждена"))
            }
            rows+=ApiJson.parseToJsonElement(encoded);hashes.putAll(fileHashes);size+=length;cursor=message.seq;fileBytes+=nextFiles
        }
        val content=buildJsonObject {
            put("version",2);put("accountId",user.toString());put("groupId",group.toString())
            put("revision",revision.toString());put("afterSeq",after);put("nextSeq",cursor)
            put("total",total);put("complete",rows.size==page.size)
            put("messages",JsonArray(rows));put("attachmentHashes",buildJsonObject {hashes.forEach {(id,hash)->put(id,hash)}})
        }.toString()
        E2eeLegacySnapshot(content,hash(content.toByteArray(Charsets.UTF_8)),rows.size,hashes.size)
    }
    private fun uuid(value: String): UUID = value.toUuidOrNull() ?: throw AppException.BadRequest("Некорректный идентификатор")
    private fun bytes(value: String, max: Int): ByteArray {
        if (value.length > (max + 2) / 3 * 4) throw AppException.PayloadTooLarge("Слишком большой зашифрованный пакет")
        val raw = try {Base64.getDecoder().decode(value)} catch (_: IllegalArgumentException) {throw AppException.BadRequest("Некорректный зашифрованный пакет")}
        if (raw.size > max) throw AppException.PayloadTooLarge("Слишком большой зашифрованный пакет")
        if (Base64.getEncoder().encodeToString(raw) != value) throw AppException.BadRequest("Неканонический base64")
        return raw
    }
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun wire(value: String, kinds: Set<Int>) {
        val b = bytes(value, 2 * 1024 * 1024)
        if (b.size < 8 || b[0] != 0.toByte() || b[1] != 1.toByte() || b[2] != 0.toByte() || b[3].toInt() !in kinds)
            throw AppException.BadRequest("Ожидается сообщение MLS 1.0")
    }
    private fun member(c: Connection, group: UUID, user: UUID) = chats.membership(c, group, user) ?: throw AppException.Forbidden("Чат недоступен")
    private fun device(c: Connection, user: UUID, id: UUID) {
        if (c.queryOne("SELECT id FROM e2ee_devices WHERE id=? AND user_id=? AND revoked_at IS NULL", id, user) {it.uuid("id")} == null)
            throw AppException.Forbidden("Устройство недоступно")
    }
    private fun participant(c: Connection, group: UUID, user: UUID, dev: UUID) {
        member(c, group, user);device(c, user, dev)
        if (c.queryOne("SELECT device_id FROM e2ee_group_devices WHERE conversation_id=? AND device_id=?", group, dev) {it.uuid("device_id")} == null)
            throw AppException.Forbidden("Устройство не включено в защищённый чат")
    }
    private fun manage(c: Connection, group: UUID, user: UUID) {
        val role = member(c, group, user)
        val direct = c.queryOne("SELECT type FROM conversations WHERE id=?", group) {it.getString("type")} == "DIRECT"
        if (!role.canManageMembers && !direct) throw AppException.Forbidden("Изменение состава доступно администратору чата")
    }
    private suspend fun rate(user: UUID) {
        val result=limiter.acquire("e2ee:$user", RateLimits.MESSAGE_SEND_LIMIT, RateLimits.MESSAGE_SEND_WINDOW)
        if (!result.allowed) throw AppException.RateLimited(result.retryAfterSeconds)
    }

    suspend fun register(user: UUID, session: UUID, request: E2eeDeviceRequest): E2eeDeviceDto {
        val dev=uuid(request.deviceId)
        if (bytes(request.signingKey,32).size != 32) throw AppException.BadRequest("Некорректный открытый ключ")
        rate(user)
        return database.transaction { c ->
            mutationGate(c,true)
            E2eeSessionProof.verify(c,user,session,request)
            val count=c.queryOne("SELECT count(*) AS n FROM e2ee_devices WHERE user_id=?",user){it.getInt("n")}!!
            if (count >= 32 && c.queryOne("SELECT id FROM e2ee_devices WHERE id=?",dev){it.uuid("id")}==null) throw AppException.Conflict("Достигнут лимит устройств")
            c.update("INSERT INTO e2ee_devices(id,user_id,signing_key) VALUES(?,?,?) ON CONFLICT DO NOTHING",dev,user,request.signingKey)
            val existing=c.queryOne("SELECT user_id,signing_key,revoked_at FROM e2ee_devices WHERE id=? FOR UPDATE",dev) {
                Triple(it.uuid("user_id"),it.getString("signing_key"),it.getTimestamp("revoked_at"))
            }!!
            if(existing.first!=user || existing.second!=request.signingKey || existing.third!=null) throw AppException.Conflict("Ключ устройства нельзя подменить")
            E2eeSessionProof.bind(c,user,session,dev)
            E2eeDeviceDto(user.toString(),dev.toString(),request.signingKey)
        }
    }
    suspend fun devices(user: UUID, group: UUID): E2eeDevices = database.readOnly { c ->
        member(c,group,user)
        val devices=c.query("""SELECT d.user_id,d.id,d.signing_key FROM e2ee_devices d JOIN conversation_members m ON m.user_id=d.user_id
            WHERE m.conversation_id=? AND m.left_at IS NULL AND d.revoked_at IS NULL ORDER BY d.id""",group) {
            E2eeDeviceDto(it.uuid("user_id").toString(),it.uuid("id").toString(),it.getString("signing_key"))
        }
        val direct=c.queryOne("SELECT type FROM conversations WHERE id=?",group){it.getString("type")}=="DIRECT"
        val allowed=devices.map {it.accountId}.distinct().associateWith {direct || member(c,group,uuid(it)).canManageMembers}
        E2eeDevices(devices.map {it.copy(canManage=allowed[it.accountId]==true)})
    }
    suspend fun publishPackage(user: UUID, dev: UUID, request: E2eePackageRequest): E2eePackageDto {
        val id=uuid(request.id);bytes(request.keyPackage,96*1024);rate(user)
        return database.transaction { c ->
            mutationGate(c)
            device(c,user,dev)
            c.queryOne("SELECT id FROM e2ee_devices WHERE id=? FOR UPDATE",dev){it.uuid("id")}
            val existing=c.queryOne("SELECT device_id,package FROM e2ee_key_packages WHERE id=?",id){it.uuid("device_id") to it.getString("package")}
            if(existing!=null) {
                if(existing.first!=dev || existing.second!=request.keyPackage) throw AppException.Conflict("Идентификатор пакета уже использован")
            } else {
                val count=c.queryOne("SELECT count(*) AS n FROM e2ee_key_packages WHERE device_id=? AND claimed_by IS NULL",dev){it.getInt("n")}!!
                if(count>=32) throw AppException.Conflict("Достаточно свободных пакетов ключей")
                c.update("INSERT INTO e2ee_key_packages(id,device_id,package) VALUES(?,?,?)",id,dev,request.keyPackage)
            }
            val available=c.queryOne("SELECT claimed_by IS NULL AS available FROM e2ee_key_packages WHERE id=?",id){it.getBoolean("available")}!!
            E2eePackageDto(id.toString(),dev.toString(),request.keyPackage,available)
        }
    }
    suspend fun claimPackage(user: UUID, group: UUID, requester: UUID, target: UUID, operation: UUID = UUID.randomUUID()): E2eePackageDto = database.transaction { c ->
        mutationGate(c)
        manage(c,group,user);device(c,user,requester)
        val targetUser=c.queryOne("SELECT user_id FROM e2ee_devices WHERE id=? AND revoked_at IS NULL",target){it.uuid("user_id")} ?: throw AppException.NotFound("Устройство")
        member(c,group,targetUser)
        c.queryOne("SELECT id FROM e2ee_devices WHERE id=? FOR UPDATE",target){it.uuid("id")}
        c.queryOne("""SELECT p.id,p.package FROM e2ee_package_claims r JOIN e2ee_key_packages p ON p.id=r.package_id
            WHERE r.conversation_id=? AND r.requester_device_id=? AND r.target_device_id=? AND r.operation_id=?""",group,requester,target,operation) {
            E2eePackageDto(it.uuid("id").toString(),target.toString(),it.getString("package"),false)
        }?.let { return@transaction it }
        val packageRow=c.queryOne("SELECT id,package FROM e2ee_key_packages WHERE device_id=? AND claimed_by IS NULL ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED",target) {
            it.uuid("id") to it.getString("package")
        } ?: throw AppException.Conflict("Устройство должно опубликовать пакет ключей")
        c.update("UPDATE e2ee_key_packages SET claimed_by=? WHERE id=?",requester,packageRow.first)
        c.update("INSERT INTO e2ee_package_claims(conversation_id,requester_device_id,target_device_id,operation_id,package_id) VALUES(?,?,?,?,?)",group,requester,target,operation,packageRow.first)
        E2eePackageDto(packageRow.first.toString(),target.toString(),packageRow.second,false)
    }
    suspend fun bootstrap(user: UUID, group: UUID, dev: UUID): E2eeReceipt = database.transaction { c ->
        mutationGate(c)
        manage(c,group,user);device(c,user,dev)
        if(!chats.lockConversation(c,group)) throw AppException.Forbidden()
        val current=c.queryOne("SELECT seq,epoch FROM e2ee_groups WHERE conversation_id=?",group){E2eeReceipt(it.getLong("seq"),it.getLong("epoch"))}
        if(current != null) {
            participant(c,group,user,dev)
            return@transaction current
        }
        if(c.queryOne("SELECT id FROM attachments WHERE conversation_id=? AND scan_status='PENDING' AND deleted_at IS NULL LIMIT 1",group){it.uuid("id")}!=null)
            throw AppException.Conflict("Сначала завершите или отмените незавершённые загрузки вложений")
        c.update("INSERT INTO e2ee_groups(conversation_id) VALUES(?)",group)
        c.update("INSERT INTO e2ee_group_devices(conversation_id,device_id) VALUES(?,?)",group,dev)
        E2eeReceipt(0,0)
    }
    suspend fun deliver(user: UUID, group: UUID, request: E2eeRelayRequest): E2eeReceipt {
        val dev=uuid(request.deviceId)
        if(!request.operationId.matches(Regex("[a-zA-Z0-9-]{1,128}")) || request.epoch < 0) throw AppException.BadRequest("Некорректная операция")
        if(request.kind !in setOf("MESSAGE","COMMIT")) throw AppException.BadRequest("Некорректный тип пакета")
        wire(request.ciphertext, if(request.kind=="MESSAGE") setOf(2) else setOf(1,2))
        request.welcome?.let { wire(it,setOf(3)) }
        if(request.kind=="MESSAGE" && (request.members!=null || request.welcome!=null)) throw AppException.BadRequest("Сообщение не меняет участников")
        val digest=hash(ApiJson.encodeToString(request).toByteArray())
        val accepted=database.readOnly { c -> participant(c,group,user,dev);receipt(c,group,dev,request.operationId,digest) }
        if(accepted!=null) return accepted
        rate(user)
        return database.transaction { c ->
            mutationGate(c)
            participant(c,group,user,dev)
            val current=c.queryOne("SELECT epoch,seq FROM e2ee_groups WHERE conversation_id=? FOR UPDATE",group){it.getLong("epoch") to it.getLong("seq")} ?: throw AppException.Conflict("Чат не инициализирован")
            receipt(c,group,dev,request.operationId,digest)?.let { return@transaction it }
            if(current.first!=request.epoch) throw AppException.Conflict("Эпоха чата изменилась; сначала получите пропущенные события")
            val old=c.query("SELECT device_id FROM e2ee_group_devices WHERE conversation_id=?",group){it.uuid("device_id")}.toSet()
            val revoked=revokedMembers(c,group)
            if(request.kind=="MESSAGE" && revoked.isNotEmpty())throw AppException.Conflict("Сначала исключите отозванные устройства и обновите ключи чата")
            val next: Set<UUID>
            if(request.kind=="COMMIT") {
                manage(c,group,user)
                val ids=request.members ?: throw AppException.BadRequest("Не указан новый состав")
                if(ids.isEmpty() || ids.size>256 || ids.distinct().size!=ids.size) throw AppException.BadRequest("Некорректный состав")
                next=ids.map(::uuid).toSet()
                if(dev !in next) throw AppException.BadRequest("Инициатор должен оставаться участником")
                // Multiple revocations may be drained one at a time, but no
                // additions or unchanged revoked membership are allowed meanwhile.
                if(revoked.isNotEmpty() && ((next-old).isNotEmpty() || (revoked-next).isEmpty()))
                    throw AppException.Conflict("Сначала исключите отозванные устройства")
                for(target in next) {
                    val owner=c.queryOne("SELECT user_id FROM e2ee_devices WHERE id=? AND (revoked_at IS NULL OR ?)",target,target in revoked){it.uuid("user_id")} ?: throw AppException.Forbidden()
                    member(c,group,owner)
                }
                if((next-old).isNotEmpty() != (request.welcome!=null)) throw AppException.BadRequest("Welcome должен соответствовать добавлению устройств")
            } else {next=old}
            val seq=Math.addExact(current.second,1);val epoch=if(request.kind=="COMMIT") Math.addExact(current.first,1) else current.first
            for(target in (old+next)-dev) {
                val welcome=target !in old
                c.update("INSERT INTO e2ee_delivery(conversation_id,device_id,seq,event_id,kind,ciphertext) VALUES(?,?,?,?,?,?)",
                    group,target,seq,UUID.randomUUID(),if(welcome) "WELCOME" else request.kind,if(welcome) request.welcome!! else request.ciphertext)
            }
            if(request.kind=="COMMIT") {
                c.update("DELETE FROM e2ee_group_devices WHERE conversation_id=?",group)
                next.forEach {c.update("INSERT INTO e2ee_group_devices(conversation_id,device_id) VALUES(?,?)",group,it)}
            }
            c.update("UPDATE e2ee_groups SET epoch=?,seq=? WHERE conversation_id=?",epoch,seq,group)
            c.update("INSERT INTO e2ee_operations(conversation_id,device_id,operation_id,request_hash,seq,epoch) VALUES(?,?,?,?,?,?)",group,dev,request.operationId,digest,seq,epoch)
            E2eeReceipt(seq,epoch)
        }
    }
    private fun receipt(c:Connection,group:UUID,dev:UUID,id:String,hash:String): E2eeReceipt? = c.queryOne(
        "SELECT request_hash,seq,epoch FROM e2ee_operations WHERE conversation_id=? AND device_id=? AND operation_id=?",group,dev,id) {
        if(it.getString("request_hash")!=hash) throw AppException.Conflict("Идентификатор операции уже использован с другим содержимым")
        E2eeReceipt(it.getLong("seq"),it.getLong("epoch"))
    }
    suspend fun events(user:UUID,group:UUID,dev:UUID,after:Long):E2eeDeliveries = database.readOnly { c ->
        if(after<0) throw AppException.BadRequest("Некорректный курсор")
        participant(c,group,user,dev)
        E2eeDeliveries(c.query("SELECT event_id,seq,kind,ciphertext FROM e2ee_delivery WHERE conversation_id=? AND device_id=? AND seq>? ORDER BY seq LIMIT 100",group,dev,after) {
            E2eeDelivery(it.uuid("event_id").toString(),it.getLong("seq"),it.getString("kind"),it.getString("ciphertext"))
        })
    }
    suspend fun upload(user:UUID,group:UUID,id:UUID,request:E2eeBlobRequest):E2eeBlobDto {
        val dev=uuid(request.deviceId);val blob=bytes(request.ciphertext,8*1024*1024+16)
        if(blob.size<16) throw AppException.BadRequest("Пустое зашифрованное вложение")
        val digest=hash(blob);rate(user)
        return database.transaction { c ->
            mutationGate(c)
            participant(c,group,user,dev)
            c.queryOne("SELECT id FROM e2ee_devices WHERE id=? FOR UPDATE",dev){it.uuid("id")}
            val existing=c.queryOne("SELECT conversation_id,owner_device_id,sha256 FROM e2ee_blobs WHERE id=?",id){Triple(it.uuid("conversation_id"),it.uuid("owner_device_id"),it.getString("sha256"))}
            if(existing!=null) {if(existing!=Triple(group,dev,digest)) throw AppException.Conflict("Идентификатор вложения уже использован")}
            else {
                val used=c.queryOne("SELECT COALESCE(sum(octet_length(ciphertext)),0) AS n FROM e2ee_blobs WHERE owner_device_id=?",dev){it.getLong("n")}!!
                if(used+blob.size>128L*1024*1024) throw AppException.Conflict("Достигнут лимит тестового хранилища E2EE")
                c.update("INSERT INTO e2ee_blobs(id,conversation_id,owner_device_id,ciphertext,sha256) VALUES(?,?,?,?,?)",id,group,dev,blob,digest)
            }
            E2eeBlobDto(id.toString(),"",digest)
        }
    }
    suspend fun download(user:UUID,group:UUID,dev:UUID,id:UUID):E2eeBlobDto = database.readOnly { c ->
        participant(c,group,user,dev)
        c.queryOne("SELECT ciphertext,sha256 FROM e2ee_blobs WHERE id=? AND conversation_id=?",id,group) {
            E2eeBlobDto(id.toString(),Base64.getEncoder().encodeToString(it.getBytes("ciphertext")),it.getString("sha256"))
        } ?: throw AppException.NotFound("Вложение")
    }
}
