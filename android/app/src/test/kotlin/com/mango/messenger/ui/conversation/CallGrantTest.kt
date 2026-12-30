package com.mango.messenger.ui.conversation

import com.mango.core.network.CallGrantDto
import com.mango.core.network.CallIceServerDto
import org.junit.Assert.assertThrows
import org.junit.Test

class CallGrantTest {
    private val grant = CallGrantDto("wss://calls.example.org", "test-token", "example")
    @Test fun relayOnlyRequiresTurn() {
        val relay = grant.copy(relayOnly = true)
        assertThrows(IllegalArgumentException::class.java) { checkCallGrant(relay) }
        val stun = CallIceServerDto(listOf("stun:example.org"), "", "")
        assertThrows(IllegalArgumentException::class.java) { checkCallGrant(relay.copy(iceServers = listOf(stun))) }
        checkCallGrant(relay.copy(iceServers = listOf(stun.copy(urls = listOf("turns:example.org:443?transport=tcp")))))
    }

    @Test fun refusesInsecureRemoteEndpoints() {
        checkCallGrant(grant)
        for (url in listOf("ws://calls.example.org", "wss://user@example.org", "wss://example.org/?secret=x")) {
            assertThrows(IllegalArgumentException::class.java) { checkCallGrant(grant.copy(url = url)) }
        }
    }
}
