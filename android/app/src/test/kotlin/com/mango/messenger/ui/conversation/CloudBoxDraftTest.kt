package com.mango.messenger.ui.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudBoxDraftTest {
    private val url = CLOUD_BOX_HOME + "s/1234567890_ABC-xyz"

    @Test fun preservesDraft() {
        assertEquals(url, cloudBoxDraft("", " $url\n"))
        assertEquals("Текст\n$url", cloudBoxDraft("Текст", url))
        assertEquals("Текст\n$url", cloudBoxDraft("Текст\n", url))
    }

    @Test fun rejectsAccountUrlsAndExtraData() {
        listOf(CLOUD_BOX_HOME, "$url?q=a", "$url#secret", "$url\nпароль", "$url/extra",
            url.replace("https:", "http:"), url.replace(".ru/", ".ru.example/"),
            CLOUD_BOX_HOME + "s/short", CLOUD_BOX_HOME + "s/" + "x".repeat(129)
        ).forEach { assertNull(cloudBoxDraft("Текст", it)) }
    }

    @Test fun doesNotTruncateDraft() {
        val draft = "x".repeat(8191 - url.length)
        assertEquals(8192, cloudBoxDraft(draft, url)?.length)
        assertNull(cloudBoxDraft(draft + "x", url))
    }
}
