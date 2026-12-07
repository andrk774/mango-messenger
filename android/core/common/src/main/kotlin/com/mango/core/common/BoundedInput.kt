package com.mango.core.common

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Bounded read available on Android 8+, without InputStream.readNBytes (API 33).
 * The stream remains open; callers own it. Pass limit + 1 to detect oversize input.
 */
fun InputStream.readUpTo(limit: Int): ByteArray {
    require(limit >= 0)
    val output = ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(minOf(limit, 8192))
    while (output.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count < 0) break
        if (count == 0) {
            val next = read()
            if (next < 0) break
            output.write(next)
        } else output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
