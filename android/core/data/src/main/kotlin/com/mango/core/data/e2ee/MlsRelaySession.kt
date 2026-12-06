package com.mango.core.data.e2ee

import com.mango.core.data.session.AccountGuard
import com.mango.core.network.e2ee.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

interface MlsRelayTransport {
    suspend fun deliver(account: String, group: String, body: E2eeRelayRequest): E2eeReceipt
    suspend fun events(account: String, group: String, device: String, after: Long): E2eeDeliveries
}

/** The verified-owner lease lasts through HTTP and refresh, so a logout/account switch waits. */
class AuthenticatedMlsRelayTransport(private val api: E2eeRemoteDataSource, private val accounts: AccountGuard, private val binding:E2eeSessionBinding) : MlsRelayTransport {
    override suspend fun deliver(account: String, group: String, body: E2eeRelayRequest): E2eeReceipt =
        checkNotNull(accounts.withVerifiedOwner { owner ->
            check(owner == account) { "E2EE account changed" }
            binding.execute(account){api.deliver(group, body)}
        }) { "E2EE session unavailable" }

    override suspend fun events(account: String, group: String, device: String, after: Long): E2eeDeliveries =
        checkNotNull(accounts.withVerifiedOwner { owner ->
            check(owner == account) { "E2EE account changed" }
            binding.execute(account){api.events(group, device, after)}
        }) { "E2EE session unavailable" }
}

/** One instance per vault; all network consumers use this coordinator.
 * A conflict or malformed response retains exact ciphertext and never falls back to plaintext.
 */
class MlsRelaySession(private val store: MlsLocalStore, private val transport: MlsRelayTransport) {
    private val gate = Mutex()
    private val json = Json
    private fun validId(value: String) = value.matches(Regex("[a-zA-Z0-9-]{1,128}"))
    private fun args(group: String) = buildJsonObject { put("group_id", group) }

    suspend fun flush(account: String): Int = gate.withLock { flushLocked(account) }
    suspend fun flushMembership(account:String):Int=gate.withLock {flushLocked(account,true)}
    private suspend fun flushLocked(account: String, membershipOnly:Boolean=false): Int {
        val identity = store.existingIdentity(account)
        val device = identity.getValue("device_id").jsonPrimitive.content
        var sent = 0
        for (initial in store.pending(account).filter {!membershipOnly||it.command!="send"}.sortedBy {it.command=="send"}.take(100)) {
            var operation=initial
            for(attempt in 0..2) {
            val commit = operation.command in listOf("add", "remove", "set_controllers")
            check(commit || operation.command == "send") { "Unsupported encrypted operation" }
            val w = json.parseToJsonElement(operation.wire).jsonObject
            val epoch = w.getValue("epoch").jsonPrimitive.long
            check(epoch in 0 until 9_007_199_254_740_991L)
            val body = E2eeRelayRequest(device, w["deliveryId"]?.jsonPrimitive?.content ?: operation.operationId, epoch, if (commit) "COMMIT" else "MESSAGE",
                w.getValue(if (commit) "commit" else "ciphertext").jsonPrimitive.content,
                if (commit) w["welcome"]?.jsonPrimitive?.contentOrNull else null,
                if (commit) w.getValue("members").jsonArray.map { it.jsonPrimitive.content } else null)
            val receipt = try {transport.deliver(account, operation.groupId, body)} catch(error:E2eeHttpException) {
                if(error.status!=409 || attempt==2)throw error
                pullLocked(account,operation.groupId,reconcilePending=commit)
                val replacement=store.rebaseOperation(account,operation.operationId)
                if(replacement==null){sent++;break}
                operation=replacement
                continue
            }
            check(receipt.sequence in 1..9_007_199_254_740_991L && receipt.epoch == epoch + if (commit) 1 else 0) {
                "Invalid relay acknowledgement; encrypted operation retained"
            }
            if (commit) {
                pullLocked(account, operation.groupId, receipt.sequence)
                store.apply(account, "commit_accepted", args(operation.groupId), acknowledgeId = operation.operationId)
            }
            else store.acknowledgeMessage(account, operation.operationId)
            // A sending receipt is not an incoming cursor: earlier peer events may be unread.
            sent++
            break
            }
        }
        return sent
    }

    suspend fun pull(account: String, group: String): Int = gate.withLock { pullLocked(account, group) }
    private suspend fun pullLocked(account: String, group: String, beforeSequence: Long? = null, reconcilePending: Boolean = false): Int {
        require(validId(group))
        val device = store.existingIdentity(account).getValue("device_id").jsonPrimitive.content
        var received = 0
        repeat(10) {
            val cursor = store.cursor(account, group)
            val events = transport.events(account, group, device, cursor).items
            check(events.size <= 100) { "Invalid encrypted delivery page" }
            var prior = cursor
            val ids = mutableSetOf<String>()
            for (event in events) {
                check(validId(event.eventId) && ids.add(event.eventId) && event.sequence > prior &&
                    event.sequence <= 9_007_199_254_740_991L && event.kind in listOf("WELCOME", "COMMIT", "MESSAGE") &&
                    event.ciphertext.length <= 2_796_204) { "Invalid encrypted delivery order or envelope" }
                prior = event.sequence
            }
            for (event in events) {
                if (beforeSequence != null && event.sequence >= beforeSequence) return received
                val welcome = event.kind == "WELCOME"
                val input = buildJsonObject {
                    put("group_id", group)
                    put(if (welcome) "welcome" else "ciphertext", event.ciphertext)
                    if(!welcome && reconcilePending)put("reconcile_pending",true)
                }
                store.apply(account, if (welcome) "join" else "receive", input, inboxId = event.eventId,
                    sequence = event.sequence, expectedKind = if (welcome) null else event.kind.lowercase(java.util.Locale.ROOT))
                received++
            }
            if (events.size < 100) return received
        }
        check(beforeSequence == null) { "Earlier messages still pending; membership operation retained for retry" }
        return received
    }

    suspend fun sync(account: String, groups: List<String>): Pair<Int, Int> = gate.withLock {
        val sent = flushLocked(account)
        var received = 0
        for (group in groups.distinct()) received += pullLocked(account, group)
        sent to received
    }
}
