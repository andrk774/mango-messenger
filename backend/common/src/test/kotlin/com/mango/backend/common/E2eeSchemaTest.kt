package com.mango.backend.common

import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class E2eeSchemaTest {
    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>?) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> call(method.name, args) } as T

    private fun connection(parts: List<Boolean>): Connection {
        var next = true
        val row = proxy<ResultSet> { name, args -> when (name) {
            "next" -> next.also { next = false }
            "getBoolean" -> parts[listOf("groups_present", "devices_present", "binding_present").indexOf(args!![0])]
            "close" -> null
            else -> error("Unexpected result call: $name")
        } }
        val statement = proxy<PreparedStatement> { name, _ -> when (name) {
            "executeQuery" -> row
            "close" -> null
            else -> error("Unexpected statement call: $name")
        } }
        return proxy { name, _ -> when (name) {
            "prepareStatement" -> statement
            else -> error("Unexpected connection call: $name")
        } }
    }

    @Test fun `legacy and complete schema are distinguished`() {
        assertEquals(false, connection(listOf(false, false, false)).hasE2eeSchema())
        assertEquals(true, connection(listOf(true, true, true)).hasE2eeSchema())
    }

    @Test fun `every partial schema fails closed`() {
        for (mask in 1..6) {
            assertFailsWith<SQLException> {
                connection((0..2).map { mask and (1 shl it) != 0 }).hasE2eeSchema()
            }
        }
    }

    @Test fun `database errors are not treated as legacy`() {
        val broken = proxy<Connection> { _, _ -> throw SQLException("unavailable") }
        assertFailsWith<SQLException> { broken.hasE2eeSchema() }
    }
}
