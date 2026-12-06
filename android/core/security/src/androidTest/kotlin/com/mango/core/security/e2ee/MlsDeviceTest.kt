package com.mango.core.security.e2ee

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64

/** Synthetic identities only. Runs the packaged ARM64 library on a physical device. */
@RunWith(AndroidJUnit4::class)
class MlsDeviceTest {
    private fun args(vararg pairs: Pair<String, Any>) = JSONObject().apply { pairs.forEach { (k,v) -> put(k,v) } }
    private fun raw(state: JSONObject?, command: String, values: JSONObject): JSONObject = JSONObject(
        MlsBridge.transition(args("state" to (state ?: JSONObject.NULL), "command" to command, "args" to values).toString()),
    )
    private class Device(var state: JSONObject? = null)
    private fun Device.call(command: String, values: JSONObject = JSONObject()): JSONObject {
        val result=raw(state,command,values)
        assertTrue("Native transition failed: ${result.optString("error")}",result.optBoolean("ok"))
        result.optJSONObject("state")?.let {state=it}
        return result.getJSONObject("output")
    }
    private fun pair(): Pair<Device,Device> {
        val a=Device();val b=Device()
        a.call("new_device",args("account_id" to "test-alice","device_id" to "test-android-a"))
        b.call("new_device",args("account_id" to "test-bob","device_id" to "test-android-b"))
        val ai=a.call("identity");val bi=b.call("identity")
        a.call("trust_device",args("identity" to bi.getJSONObject("identity"),"confirmed_fingerprint" to bi.getString("fingerprint")))
        b.call("trust_device",args("identity" to ai.getJSONObject("identity"),"confirmed_fingerprint" to ai.getString("fingerprint")))
        a.call("create",args("group_id" to "test-chat"))
        val kp=b.call("key_package")
        val added=a.call("add",args("group_id" to "test-chat","key_packages" to JSONArray().put(kp.getString("key_package")),"expected_devices" to JSONArray().put("test-android-b")))
        a.call("commit_accepted",args("group_id" to "test-chat"))
        b.call("join",args("group_id" to "test-chat","welcome" to added.getString("welcome")))
        return a to b
    }
    @Test fun packagedLibraryEncryptsAndDecryptsAfterStateReload() {
        val (a,b)=pair();val text=Base64.getEncoder().encodeToString("Тест Galaxy 🥭".toByteArray())
        val sent=a.call("send",args("group_id" to "test-chat","plaintext" to text))
        val reopened=Device(JSONObject(b.state.toString()))
        val received=reopened.call("receive",args("group_id" to "test-chat","ciphertext" to sent.getString("ciphertext")))
        assertEquals(text,received.getString("plaintext"))
        assertEquals("test-alice",received.getJSONObject("sender").getString("account_id"))
    }
    @Test fun tamperedCiphertextAndReplayAreRejected() {
        val (a,b)=pair();val sent=a.call("send",args("group_id" to "test-chat","plaintext" to "dGVzdA=="))
        val bytes=Base64.getDecoder().decode(sent.getString("ciphertext"));bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
        assertFalse(raw(b.state,"receive",args("group_id" to "test-chat","ciphertext" to Base64.getEncoder().encodeToString(bytes))).getBoolean("ok"))
        b.call("receive",args("group_id" to "test-chat","ciphertext" to sent.getString("ciphertext")))
        assertFalse(raw(b.state,"receive",args("group_id" to "test-chat","ciphertext" to sent.getString("ciphertext"))).getBoolean("ok"))
    }
    @Test fun readonlyArchiveRejectsWrongRecoveryKey() {
        val a=Device()
        val key=a.call("recovery_key").getString("key")
        val plaintext=Base64.getEncoder().encodeToString("""{"version":1,"account_id":"test-alice","records":[]}""".toByteArray())
        val encrypted=a.call("history_encrypt",args("account_id" to "test-alice","archive_id" to "test-archive","key" to key,"plaintext" to plaintext))
        val request=args("account_id" to "test-alice","archive_id" to "test-archive","key" to key,"nonce" to encrypted.getString("nonce"),"ciphertext" to encrypted.getString("ciphertext"))
        assertTrue(a.call("history_decrypt",request).getBoolean("read_only"))
        request.put("key",a.call("recovery_key").getString("key"))
        assertFalse(raw(null,"history_decrypt",request).getBoolean("ok"))
        assertNull(a.state)
    }
    @Test fun archiveV2KeepsFileBytesWithoutNetworkOrSendingState() {
        val a=Device();val original=Base64.getEncoder().encodeToString("Synthetic Galaxy archive file".toByteArray())
        val file=a.call("attachment_encrypt",args("group_id" to "test-chat","attachment_id" to "test-file","plaintext" to original))
        val records=JSONArray().put(args("id" to "m","group_id" to "test-chat","content" to "synthetic reading record"))
        val blobs=JSONArray().put(args("groupId" to "test-chat","id" to "test-file","ciphertext" to file.getString("ciphertext")))
        val payload=args("version" to 2,"account_id" to "test-alice","records" to records,"blobs" to blobs).toString()
        val key=a.call("recovery_key").getString("key")
        val archive=a.call("history_encrypt",args("account_id" to "test-alice","archive_id" to "v2","key" to key,"plaintext" to Base64.getEncoder().encodeToString(payload.toByteArray())))
        val recovered=a.call("history_decrypt",args("account_id" to "test-alice","archive_id" to "v2","key" to key,"nonce" to archive.getString("nonce"),"ciphertext" to archive.getString("ciphertext")))
        val decoded=JSONObject(String(Base64.getDecoder().decode(recovered.getString("plaintext"))))
        val bytes=a.call("attachment_decrypt",args("group_id" to "test-chat","attachment_id" to "test-file","key" to file.getString("key"),"nonce" to file.getString("nonce"),"ciphertext" to decoded.getJSONArray("blobs").getJSONObject(0).getString("ciphertext")))
        assertEquals(original,bytes.getString("plaintext"));assertNull(a.state)
    }
}
