package com.mango.core.data.e2ee

import androidx.room.withTransaction
import com.mango.core.database.e2ee.*
import com.mango.core.security.e2ee.MlsBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.UUID

fun interface MlsEngine { fun transition(request: String): String }

/** All wire leaves this class only after the Room transaction has committed.
 * No plaintext-network fallback exists here. The caller must pass its authenticated account.
 */
class MlsLocalStore(
    private val database: E2eeDatabase,
    private val engine: MlsEngine = MlsEngine { MlsBridge.transition(it) },
) {
    private val json = Json { ignoreUnknownKeys = false }
    private val dao get() = database.e2ee()
    val legacy = LegacyPageStore(database)
    private fun id(value: String) { require(value.matches(Regex("[a-zA-Z0-9-]{1,128}"))) { "Invalid E2EE identifier" } }
    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
    private fun objectOf(vararg values: Pair<String, String>) = buildJsonObject { values.forEach { (k,v) -> put(k,v) } }

    suspend fun initialize(account: String): JsonObject = withContext(Dispatchers.IO) {
        id(account)
        database.withTransaction {
            dao.state(account)?.let { return@withTransaction json.parseToJsonElement(it.privateState).jsonObject.getValue("identity").jsonObject }
            val result = execute(null, "new_device", objectOf("account_id" to account, "device_id" to UUID.randomUUID().toString()))
            val state = result.getValue("state").jsonObject
            verifyState(account, 0, state)
            dao.state(E2eeState(account, 1, state.toString()))
            state.getValue("identity").jsonObject
        }
    }

    suspend fun apply(account: String, command: String, args: JsonObject, outboxId: String? = null,
        inboxId: String? = null, acknowledgeId: String? = null, sequence: Long? = null,
        expectedKind: String? = null): JsonObject = withContext(Dispatchers.IO) {
        id(account); listOfNotNull(outboxId, inboxId, acknowledgeId).forEach(::id)
        check(outboxId == null || inboxId == null)
        check((command in listOf("send", "add", "remove", "set_controllers")) == (outboxId != null)) { "Durable outbox ID required" }
        check((command in listOf("receive", "join")) == (inboxId != null)) { "Durable inbox ID required" }
        check((command == "commit_accepted") == (acknowledgeId != null)) { "Queued membership acknowledgement required" }
        require(sequence == null || (inboxId != null && sequence in 1..9_007_199_254_740_991L)) { "Invalid relay cursor" }
        require(expectedKind == null || (command == "receive" && expectedKind in listOf("message", "commit")))
        val group = args["group_id"]?.jsonPrimitive?.content.orEmpty()
        if (group.isNotEmpty()) id(group)
        database.withTransaction {
            outboxId?.let { operation -> dao.pending(account, operation)?.let { existing ->
                check(existing.groupId == group && existing.command == command) { "Operation ID conflict" }
                check(json.parseToJsonElement(checkNotNull(dao.history(account,operation)).content).jsonObject["request"]==args) { "Operation ID reused with different content" }
                return@withTransaction json.parseToJsonElement(existing.wire).jsonObject
            } }
            outboxId?.let { operation -> dao.history(account, operation)?.let { existing ->
                val content=json.parseToJsonElement(existing.content).jsonObject
                check(existing.outgoing && existing.groupId==group && content["command"]?.jsonPrimitive?.content==command && content["request"]==args) { "Operation ID conflict" }
                return@withTransaction content.getValue("wire").jsonObject
            } }
            val hash = if (inboxId == null) null else MessageDigest.getInstance("SHA-256")
                .digest(JsonArray(listOf(JsonPrimitive(command), JsonPrimitive(group), args["ciphertext"] ?: args.getValue("welcome"))).toString().toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            inboxId?.let { event -> dao.received(account, event)?.let { existing ->
                check(existing.wireHash == hash) { "Relay event ID conflict" }
                check(existing.groupId == group && existing.sequence == sequence) { "Relay event sequence conflict" }
                val saved = json.parseToJsonElement(checkNotNull(dao.history(account, event)).content).jsonObject
                check(expectedKind == null || saved["kind"]?.jsonPrimitive?.content == expectedKind) { "Relay event kind conflict" }
                return@withTransaction saved
            } }
            if (sequence != null) check(sequence > (dao.cursor(account, group) ?: 0)) { "Relay event order conflict" }
            val before = checkNotNull(dao.state(account)) { "E2EE device not initialized" }
            val result = execute(json.parseToJsonElement(before.privateState), command, args)
            val state = result.getValue("state").jsonObject
            verifyState(account, before.revision, state)
            val output = result.getValue("output").jsonObject
            check(expectedKind == null || output["kind"]?.jsonPrimitive?.content == expectedKind) { "Relay event kind conflict" }
            if (acknowledgeId != null) {
                val pending = checkNotNull(dao.pending(account, acknowledgeId)) { "Pending membership operation unavailable" }
                check(pending.groupId == group && pending.command in listOf("add", "remove", "set_controllers"))
                dao.acknowledge(account, acknowledgeId)
            }
            if (outboxId != null) {
                val wire = buildJsonObject {
                    (if (command == "send") listOf("ciphertext", "epoch") else listOf("commit", "welcome", "epoch", "members"))
                        .forEach { field -> output[field]?.let { put(field, it) } }
                }
                check(wire[if (command == "send") "ciphertext" else "commit"]?.jsonPrimitive?.content?.isNotEmpty() == true)
                dao.enqueue(E2eeOutbox(account, outboxId, group, command, wire.toString(), System.currentTimeMillis(), before.revision + 1))
            }
            val historyId = inboxId ?: outboxId
            if (historyId != null) {
                val content = buildJsonObject {
                    if (command == "send") {put("kind", "message");put("plaintext", args.getValue("plaintext"))} else output.forEach {(k,v)->put(k,v)}
                    if(outboxId!=null) {put("outgoing",true);put("command",command);put("wire",json.parseToJsonElement(dao.pending(account,outboxId)!!.wire));put("request",args)}
                }
                dao.history(E2eeHistory(account, historyId, group, content.toString(), outboxId != null, System.currentTimeMillis()))
            }
            if (inboxId != null) dao.received(E2eeInbox(account, inboxId, checkNotNull(hash), group, sequence))
            if (sequence != null) dao.cursor(E2eeCursor(account, group, sequence))
            dao.state(E2eeState(account, before.revision + 1, state.toString()))
            output
        }
    }

    /** Called only after an exact-wire HTTP conflict and authenticated incoming commits.
     * Fresh MLS encryption and a new transport ID are atomic; the logical message stays put. */
    suspend fun rebaseMessage(account: String, operation: String): E2eeOutbox = checkNotNull(rebaseOperation(account, operation))

    suspend fun rebaseOperation(account: String, operation: String): E2eeOutbox? = withContext(Dispatchers.IO) {
        id(account);id(operation)
        database.withTransaction {
            val pending=checkNotNull(dao.pending(account,operation));check(pending.command in listOf("send","add","remove","set_controllers"))
            val previous=checkNotNull(dao.history(account,operation));check(previous.outgoing && previous.groupId==pending.groupId)
            val content=json.parseToJsonElement(previous.content).jsonObject
            val request=content.getValue("request").jsonObject
            check(request.string("group_id")==pending.groupId)
            val before=checkNotNull(dao.state(account));val state=json.parseToJsonElement(before.privateState)
            val info=execute(state,"group_info",objectOf("group_id" to pending.groupId)).getValue("output").jsonObject
            val oldWire=json.parseToJsonElement(pending.wire).jsonObject
            check(!info.getValue("commit_pending").jsonPrimitive.boolean && info.getValue("epoch").jsonPrimitive.long>oldWire.getValue("epoch").jsonPrimitive.long) {"No authenticated epoch advancement; message retained"}
            val membership=pending.command!="send"
            val retry=if(membership)buildJsonObject {
                request.forEach {(k,v)->put(k,v)}
                put("membership_command",pending.command);put("old_epoch",oldWire.getValue("epoch"))
            }else request
            val result=execute(state,if(membership)"rebase_membership" else "send",retry);val next=result.getValue("state").jsonObject
            verifyState(account,before.revision,next)
            val output=result.getValue("output").jsonObject
            val satisfied=membership && output["no_change"]?.jsonPrimitive?.boolean==true
            val wire=buildJsonObject {
                (if(membership)listOf("commit","welcome","epoch","members") else listOf("ciphertext","epoch"))
                    .forEach {field->output[field]?.let {put(field,it)}}
                put("deliveryId",UUID.randomUUID().toString())
                if(satisfied)put("no_change",true)
            }
            check(satisfied || wire[if(membership)"commit" else "ciphertext"]?.jsonPrimitive?.content?.isNotEmpty()==true)
            val replacement=pending.copy(wire=wire.toString(),revision=before.revision+1)
            val history=buildJsonObject {content.forEach {(k,v)->put(k,v)};put("wire",wire);output["policy_conflict"]?.let {put("policy_conflict",it)}}
            if(satisfied)dao.acknowledge(account,operation) else check(dao.replacePending(replacement)==1)
            check(dao.replaceHistory(previous.copy(content=history.toString()))==1)
            dao.state(E2eeState(account,before.revision+1,next.toString()))
            if(satisfied)null else replacement
        }
    }

    suspend fun acknowledgeMessage(account: String, operation: String) = database.withTransaction {
        val record = dao.pending(account, operation)
        check(record == null || record.command == "send") { "Use commit_accepted for membership changes" }
        dao.acknowledge(account, operation)
    }

    suspend fun pending(account: String): List<E2eeOutbox> = dao.pending(account)
    suspend fun groups(account: String): List<String> = dao.state(account)?.let {
        json.parseToJsonElement(it.privateState).jsonObject["groups"]?.jsonArray?.map { g -> g.jsonPrimitive.content }
    }.orEmpty()
    suspend fun trustedDevices(account: String): JsonObject = dao.state(account)?.let {
        json.parseToJsonElement(it.privateState).jsonObject.getValue("trusted").jsonObject
    } ?: buildJsonObject {}
    suspend fun setting(account: String, name: String): JsonElement? = dao.setting(account, name)?.let(json::parseToJsonElement)
    suspend fun setting(account: String, name: String, value: JsonElement) = dao.setting(E2eeSetting(account, name, value.toString()))
    private suspend fun baseRecoverySnapshot(account:String,includeBlobs:Boolean=true):JsonObject?=withContext(Dispatchers.IO) {
        database.withTransaction {
            legacy.readingSnapshot(account,includeBlobs)?.let {return@withTransaction it}
            val header=dao.setting(account,"readonly-recovery-manifest")?.let {json.parseToJsonElement(it).jsonObject}
                ?: return@withTransaction dao.setting(account,"readonly-recovery")?.let {json.parseToJsonElement(it).jsonObject}
            val count=header.getValue("parts").jsonPrimitive.int
            val expected=header.getValue("bytes").jsonPrimitive.int
            require(count in 1..256 && expected in 1..RecoveryPayload.MAX_BYTES && header.string("encoding")=="base64")
            val bytes=ByteArray(expected);var offset=0
            try {
                repeat(count) {i->
                    val part=checkNotNull(dao.setting(account,"readonly-recovery-part-$i")) {"Повреждено локальное хранилище архива"}
                    val decoded=json.parseToJsonElement(part).jsonPrimitive.content
                    require(decoded.length<=87_384)
                    val chunk=EncryptedEnvelope.decode(decoded)
                    try {require(chunk.size<=64*1024 && offset+chunk.size<=expected);chunk.copyInto(bytes,offset);offset+=chunk.size}finally {chunk.fill(0)}
                }
                check(offset==expected && EncryptedEnvelope.digest(bytes)==header.string("sha256")) {"Повреждено локальное хранилище архива"}
                json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            }finally {bytes.fill(0)}
        }
    }
    suspend fun recoverySnapshot(account:String,includeBlobs:Boolean=true):JsonObject? {
        val base=baseRecoverySnapshot(account,includeBlobs)
        val pages=legacy.snapshot(account,includeBlobs)
        if(pages.isEmpty())return base?.let {if(includeBlobs)it else buildJsonObject {put("records",it.getValue("records"));put("blobs",JsonArray(it.getValue("blobs").jsonArray.map {b->buildJsonObject {put("groupId",b.jsonObject.getValue("groupId"));put("id",b.jsonObject.getValue("id"))}}))}}
        val records=base?.get("records")?.jsonArray.orEmpty().filter {r->val row=r.jsonObject;!(row.string("group_id") in pages && Json.parseToJsonElement(row.string("content")).jsonObject["origin"]?.jsonPrimitive?.content=="legacy-import")}.toMutableList()
        val blobs=base?.get("blobs")?.jsonArray.orEmpty().toMutableList()
        for((group,page) in pages){
            records.addAll(page.getValue("records").jsonArray)
            val ids=page.getValue("blobs").jsonArray.map {it.jsonObject.string("id")}.toSet()
            blobs.removeAll {it.jsonObject.string("groupId")==group && it.jsonObject.string("id") in ids}
            blobs.addAll(page.getValue("blobs").jsonArray)
        }
        val refs=RecoveryPayload.references(JsonArray(records))
        return buildJsonObject {put("records",JsonArray(records));put("blobs",JsonArray(blobs.filter {it.jsonObject.let {b->b.string("groupId")+":"+b.string("id") in refs}}.map {b->if(includeBlobs)b else buildJsonObject {put("groupId",b.jsonObject.getValue("groupId"));put("id",b.jsonObject.getValue("id"))}}))}
    }
    suspend fun recoveryBlob(account:String,group:String,id:String):JsonObject? = legacy.activeBlob(account,group,id)
        ?:legacy.readingBlob(account,group,id)
        ?:baseRecoverySnapshot(account)?.get("blobs")?.jsonArray?.map {it.jsonObject}?.firstOrNull {it.string("groupId")==group && it.string("id")==id}
    suspend fun mergeRecoverySnapshot(account:String,records:JsonArray,blobs:JsonArray)=withContext(Dispatchers.IO) {
        database.withTransaction {
            val prior=recoverySnapshot(account)
            val merged=RecoveryPayload.records((setting(account,"readonly-history") as? JsonArray).orEmpty(),prior?.get("records")?.jsonArray.orEmpty(),records)
            val combined=buildJsonObject {put("records",merged);put("blobs",RecoveryPayload.blobs(merged,prior?.get("blobs")?.jsonArray.orEmpty(),blobs))}
            legacy.saveReadingSnapshot(account,combined)
        }
    }
    suspend fun saveRecoverySnapshot(account:String,value:JsonObject)=withContext(Dispatchers.IO) {
        if(value.containsKey("records") && value.containsKey("blobs"))return@withContext legacy.saveReadingSnapshot(account,value)
        val bytes=RecoveryPayload.bounded(value)
        try {
            val count=(bytes.size+64*1024-1)/(64*1024)
            val header=buildJsonObject {put("parts",count);put("bytes",bytes.size);put("sha256",EncryptedEnvelope.digest(bytes));put("encoding","base64")}
            // SQLCipher rows stay below CursorWindow limits. All chunks and the
            // manifest replace the prior snapshot in a single Room transaction.
            database.withTransaction {
                dao.deleteRecoveryParts(account)
                repeat(count) {i->
                    val chunk=bytes.copyOfRange(i*64*1024,minOf(bytes.size,(i+1)*64*1024))
                    try {dao.setting(E2eeSetting(account,"readonly-recovery-part-$i",JsonPrimitive(EncryptedEnvelope.encode(chunk)).toString()))}
                    finally {chunk.fill(0)}
                }
                dao.setting(E2eeSetting(account,"readonly-recovery-manifest",header.toString()))
            }
        } finally {bytes.fill(0)}
    }
    suspend fun stateless(command: String, args: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        check(command == "recovery_key" || command.startsWith("history_") || command.startsWith("attachment_"))
        execute(null, command, args).getValue("output").jsonObject
    }
    suspend fun existingIdentity(account: String): JsonObject {
        id(account)
        val state = json.parseToJsonElement(checkNotNull(dao.state(account)) { "E2EE device not initialized" }.privateState).jsonObject
        val identity = state.getValue("identity").jsonObject
        check(identity.string("account_id") == account) { "Account binding mismatch" }
        return identity
    }
    suspend fun cursor(account: String, group: String): Long = dao.cursor(account, group) ?: 0
    suspend fun history(account: String, group: String): List<E2eeHistory> = dao.historyForGroup(account, group)
    suspend fun allHistory(account: String): List<E2eeHistory> = dao.allHistory(account)
    suspend fun uploads(account: String): List<E2eeUpload> = withContext(Dispatchers.IO) {
        id(account)
        // One read transaction keeps headers/chunks consistent with queue removal.
        // CAST AS BLOB slices UTF-8 bytes without splitting/replacing characters.
        // This also reads previously staged large rows without a schema migration.
        database.withTransaction {
            dao.uploadHeaders(account).map { header ->
                require(header.contentBytes in 1..12*1024*1024) {"Неверный размер локального вложения"}
                val bytes=ByteArray(header.contentBytes);var offset=0
                try {
                    while(offset<bytes.size) {
                        val size=minOf(64*1024,bytes.size-offset)
                        val chunk=checkNotNull(dao.uploadChunk(account,header.operationId,offset+1,size)) {"Локальное вложение отсутствует"}
                        try {check(chunk.size==size) {"Локальное вложение повреждено"};chunk.copyInto(bytes,offset);offset+=size}
                        finally {chunk.fill(0)}
                    }
                    E2eeUpload(header.accountId,header.operationId,header.groupId,bytes.toString(Charsets.UTF_8),header.createdAt)
                } finally {bytes.fill(0)}
            }
        }
    }
    suspend fun stageUpload(value: E2eeUpload) = withContext(Dispatchers.IO) {
        id(value.accountId);id(value.operationId);id(value.groupId)
        val bytes=value.content.toByteArray(Charsets.UTF_8)
        try {require(bytes.size in 1..12*1024*1024) {"Слишком большое локальное вложение"}}
        finally {bytes.fill(0)}
        dao.upload(value)
    }
    suspend fun finishUpload(account: String, operation: String) = dao.finishUpload(account,operation)

    private fun verifyState(account: String, revision: Long, state: JsonObject) {
        check(state.getValue("identity").jsonObject.string("account_id") == account) { "Account binding mismatch" }
        check(state.getValue("revision").jsonPrimitive.long == revision + 1) { "Invalid state revision" }
    }
    private fun execute(state: JsonElement?, command: String, args: JsonObject): JsonObject {
        val request = buildJsonObject { put("state", state ?: JsonNull); put("command", command); put("args", args) }
        val raw = try { engine.transition(request.toString()) } catch (e: LinkageError) {
            throw IllegalStateException("Модуль шифрования недоступен на этом устройстве. Отправка остановлена.", e)
        }
        val result = json.parseToJsonElement(raw).jsonObject
        check(result["ok"]?.jsonPrimitive?.boolean == true) { result["error"]?.jsonPrimitive?.content ?: "E2EE operation failed" }
        return result
    }
}
