package com.mango.core.network

import com.mango.core.network.api.NoticeAction
import com.mango.core.network.api.NoticePage
import com.mango.core.network.api.NoticePreferences
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationApiTest {
    @Test fun serverMessageIncludesOfficialFlagAndCanOpenChat() {
        val page = NetworkJson.decodeFromString<NoticePage>("""
            {"unread":1,"hasMore":false,"items":[{"id":"n","title":"Сервис Mango","kind":"service",
              "body":"Тест","createdAt":"2026-12-24T10:01:02Z","official":true,"read":false,
              "conversationId":"c","messageId":"m","taskId":null}]}
        """.trimIndent())
        assertTrue(page.items.single().official)
        assertFalse(page.items.single().read)
        assertEquals("c", page.items.single().conversationId)
        assertEquals(1, page.unread)
        val request = NetworkJson.encodeToString(NoticeAction("read", page.items.single().id))
        assertEquals("n", NetworkJson.parseToJsonElement(request).jsonObject.getValue("id").jsonPrimitive.content)
    }

    @Test fun overnightWindowAndOptOutSurviveSerialization() {
        val prefs = NoticePreferences(true, true, false, false, true, 1320, 420, "Asia/Yekaterinburg")
        val json = NetworkJson.encodeToString(prefs)
        assertEquals(prefs, NetworkJson.decodeFromString<NoticePreferences>(json))
    }
}
