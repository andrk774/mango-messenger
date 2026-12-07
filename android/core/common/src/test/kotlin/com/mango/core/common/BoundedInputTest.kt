package com.mango.core.common

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class BoundedInputTest {
    @Test fun stopsAtLimitAndLeavesRemainingBytesUnread() {
        val input = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3), input.readUpTo(3))
        assertEquals(4, input.read())
        assertArrayEquals(byteArrayOf(), input.readUpTo(0))
    }

    @Test fun handlesShortReadsAndEndOfStream() {
        val input = object : InputStream() {
            private var next = 0
            override fun read(): Int = if (next < 5) next++ else -1
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val value = read()
                if (value < 0) return -1
                bytes[offset] = value.toByte()
                return 1
            }
        }
        assertArrayEquals(byteArrayOf(0, 1, 2, 3, 4), input.readUpTo(100))
    }
}
