package com.mango.messenger.ui.settings

/** Exact assets and gift endpoints only; this bridge is not a general-purpose HTTP proxy. */
internal class GiftPagePolicy(baseUrl: String) {
    private val origin = java.net.URI(baseUrl)
    val entryUrl = baseUrl.trimEnd('/') + "/web/gifts.html"
    private val assets = setOf("/web/gifts.html", "/web/gifts-page.js", "/web/gifts-ui.js", "/web/gifts.css", "/web/mango-mark.svg")
    private val uuid = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    fun allowsAsset(url: String): Boolean = runCatching {
        val target = java.net.URI(url)
        target.scheme in setOf("https", "http") && target.scheme == origin.scheme &&
            target.host != null && target.host.equals(origin.host, true) && target.port == origin.port &&
            target.rawUserInfo == null && target.rawQuery == null && target.rawFragment == null && target.rawPath in assets
    }.getOrDefault(false)
    fun allowsApi(path: String, method: String): Boolean {
        if (method == "POST") return path in setOf("/gifts/actions", "/gifts/generate")
        if (method != "GET") return false
        return path in setOf("/users/me", "/users/me/account", "/gifts/catalog", "/gifts", "/ai/images/status") ||
            Regex("/gifts/(art/$uuid|$uuid/history)").matches(path) ||
            Regex("/gifts\\?offset=[0-9]{1,7}(&market=true|&owner=$uuid)?").matches(path)
    }
}
