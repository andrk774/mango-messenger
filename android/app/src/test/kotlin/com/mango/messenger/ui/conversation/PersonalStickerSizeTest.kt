package com.mango.messenger.ui.conversation

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PersonalStickerSizeTest {
    @Test fun readsExactlyAtLimitAndRejectsOversizeStream(){
        val data=ByteArray(8193){7}
        assertArrayEquals(data,data.inputStream().readBytesLimited(data.size))
        assertThrows(IllegalArgumentException::class.java){data.inputStream().readBytesLimited(data.size-1)}
    }
}
