package com.mango.messenger.ui.settings

import org.junit.Assert.*
import org.junit.Test

class GiftPagePolicyTest {
    private val policy = GiftPagePolicy("https://messenger.mangoecosystem.ru")
    @Test fun assetsCannotEscapeOriginOrAllowOtherApplicationPages() {
        assertTrue(policy.allowsAsset(policy.entryUrl))
        assertTrue(policy.allowsAsset("https://messenger.mangoecosystem.ru/web/gifts-ui.js"))
        for (url in listOf("http://messenger.mangoecosystem.ru/web/gifts.html", "https://evil.example/web/gifts.html",
            "https://messenger.mangoecosystem.ru.evil.example/web/gifts.html", "https://other@messenger.mangoecosystem.ru/web/gifts.html",
            "https://messenger.mangoecosystem.ru/admin/", "https://messenger.mangoecosystem.ru/web/gifts.html?url=evil",
            "https://messenger.mangoecosystem.ru/web/%67ifts.html", "file:///web/gifts.html")) assertFalse(url,policy.allowsAsset(url))
    }
    @Test fun onlyGiftActionsAndBoundedReadEndpointsAreAllowed() {
        assertTrue(policy.allowsApi("/gifts/actions","POST"))
        assertTrue(policy.allowsApi("/gifts/generate","POST"))
        assertTrue(policy.allowsApi("/ai/images/status","GET"))
        assertFalse(policy.allowsApi("/ai/images/status","POST"))
        assertFalse(policy.allowsApi("/ai/images/status?key=1","GET"))
        assertFalse(policy.allowsApi("/ai/images","GET"))
        assertFalse(policy.allowsApi("/ai/images","POST"))
        assertFalse(policy.allowsApi("/admin/image-ai","GET"))
        assertTrue(policy.allowsApi("/gifts?offset=50&market=true","GET"))
        assertTrue(policy.allowsApi("/gifts/art/00000000-0000-4000-8000-000000000001","GET"))
        for (path in listOf("/admin/users", "/users/me", "/auth/login", "/gifts/../admin", "/gifts%2factions"))
            assertFalse(path,policy.allowsApi(path,"POST"))
        for (path in listOf("/gifts?offset=0&extra=secret", "/gifts?offset=-1", "/gifts/../../admin/users", "//evil.example", "/users/me?token=1"))
            assertFalse(path,policy.allowsApi(path,"GET"))
        assertFalse(policy.allowsApi("/gifts/actions","DELETE"))
    }
}
