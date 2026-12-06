package com.mango.core.data.e2ee

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mango.core.database.EncryptedDatabaseFactory
import com.mango.core.database.e2ee.E2eeDatabase
import com.mango.core.network.e2ee.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RelayInteropDeviceTest {
    private fun JsonObject.str(k:String)=getValue(k).jsonPrimitive.content
    private fun args(vararg pairs:Pair<String,String>)=buildJsonObject {pairs.forEach {(k,v)->put(k,v)}}
    @Test fun actualGalaxyAndBrowserRelay()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>();val folder=File(context.filesDir,"relay-interop")
        val config=Json.parseToJsonElement(File(folder,"config.json").readText()).jsonObject
        val account=config.str("account");val group=config.str("group");val base=config.str("base")
        require(base=="http://127.0.0.1:18097")
        val name=config.str("database");require(name.matches(Regex("relay-interop-[a-f0-9-]+.db")))
        val phase=InstrumentationRegistry.getArguments().getString("phase")!!
        val db=Room.databaseBuilder(context,E2eeDatabase::class.java,name).openHelperFactory(EncryptedDatabaseFactory(context)).build()
        val store=MlsLocalStore(db)
        fun http(path:String,body:JsonElement?=null):JsonElement {
            val connection=URI(base+"/v1"+path).toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout=10000;connection.readTimeout=20000
                connection.setRequestProperty("Authorization","Bearer "+config.str("token"))
                if(body!=null){connection.requestMethod="POST";connection.doOutput=true;connection.setRequestProperty("Content-Type","application/json");connection.outputStream.use {it.write(body.toString().toByteArray())}}
                check(connection.responseCode in 200..299) {"Synthetic relay HTTP ${connection.responseCode}"}
                return connection.inputStream.bufferedReader().use {Json.parseToJsonElement(it.readText())}
            }finally{connection.disconnect()}
        }
        try {
            if(phase=="prepare") {
                val identity=store.initialize(account);val dev=identity.str("device_id")
                val challenge=http("/e2ee/session-challenge").jsonObject
                val proof=store.apply(account,"session_proof",args("session_id" to challenge.str("sessionId"),"challenge" to challenge.str("challenge")))
                val registered=http("/e2ee/devices",args("deviceId" to dev,"signingKey" to identity.str("signing_key"),"sessionId" to challenge.str("sessionId"),"challenge" to challenge.str("challenge"),"signature" to proof.str("signature"))).jsonObject
                assertEquals(account,registered.str("accountId"));assertEquals(dev,registered.str("deviceId"))
                val pkg=store.apply(account,"key_package",buildJsonObject{})
                http("/e2ee/devices/$dev/packages",args("id" to UUID.randomUUID().toString(),"keyPackage" to pkg.str("key_package")))
                val card=store.apply(account,"identity",buildJsonObject{})
                File(folder,"public-card.json").writeText(buildJsonObject {put("version",1);put("identity",card.getValue("identity"));put("fingerprint",card.getValue("fingerprint"))}.toString())
            } else {
                val cards=Json.parseToJsonElement(File(folder,"peer-card.json").readText()).jsonArray
                for(value in cards){val card=value.jsonObject
                    store.apply(account,"trust_device",buildJsonObject {put("identity",card.getValue("identity"));put("confirmed_fingerprint",card.getValue("fingerprint"))})
                }
                val transport=object:MlsRelayTransport {
                    override suspend fun deliver(account:String,group:String,body:E2eeRelayRequest):E2eeReceipt=Json.decodeFromString(http("/e2ee/conversations/$group/events",Json.parseToJsonElement(Json.encodeToString(body))).toString())
                    override suspend fun events(account:String,group:String,device:String,after:Long):E2eeDeliveries=Json.decodeFromString(http("/e2ee/conversations/$group/events?deviceId=$device&after=$after").toString())
                }
                val relay=MlsRelaySession(store,transport);val identity=store.existingIdentity(account)
                if(phase=="queue") {
                    relay.sync(account,listOf(group))
                    val contents=store.history(account,group).map {Json.parseToJsonElement(it.content).jsonObject}.filter {it["kind"]?.jsonPrimitive?.content=="message"}
                    val messages=contents.map {Json.parseToJsonElement(EncryptedEnvelope.decode(it.str("plaintext")).toString(Charsets.UTF_8)).jsonObject}
                    assertTrue(messages.any {it.str("body")=="Browser to Galaxy final relay"})
                    val message=messages.first {it.str("body")=="Browser file to Galaxy"};val descriptor=EncryptedEnvelope.attachments(message).single()
                    val blob=http("/e2ee/conversations/$group/blobs/${descriptor.str("id")}?deviceId=${identity.str("device_id")}").jsonObject
                    val decrypted=store.stateless("attachment_decrypt",args("group_id" to group,"attachment_id" to descriptor.str("id"),"key" to descriptor.str("key"),"nonce" to descriptor.str("nonce"),"ciphertext" to blob.str("ciphertext")))
                    assertEquals("Synthetic file for real Galaxy",EncryptedEnvelope.decode(decrypted.str("plaintext")).toString(Charsets.UTF_8))
                    val id=UUID.randomUUID().toString()
                    val envelope=buildJsonObject {put("version",1);put("id",id);put("kind","text");put("body","Galaxy after process restart");put("createdAt",java.time.Instant.now().toString());put("replyToId",JsonNull)}
                    store.apply(account,"send",args("group_id" to group,"plaintext" to EncryptedEnvelope.encode(envelope.toString().toByteArray())),outboxId=id)
                    assertEquals(1,store.pending(account).size)
                    File(folder,"queued-identity.json").writeText(identity.toString())
                } else {
                    require(phase=="flush")
                    assertEquals(Json.parseToJsonElement(File(folder,"queued-identity.json").readText()),identity)
                    assertEquals(1,store.pending(account).size);relay.sync(account,listOf(group));relay.sync(account,listOf(group))
                    assertTrue(store.pending(account).isEmpty())
                }
            }
        }finally {db.close();if(phase=="flush")context.deleteDatabase(name)}
    }
}
