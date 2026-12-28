package com.mango.messenger.ui.conversation

/** SavedState contains only ordered URI metadata, never attachment bytes. */
internal fun restoreDraftAttachments(items: List<String>): List<SelectedAttachment> = items.take(20).mapNotNull { value ->
    runCatching {
        val item = org.json.JSONObject(value)
        SelectedAttachment(android.net.Uri.parse(item.getString("uri")), item.getString("name"), item.getString("mime"), if (item.isNull("size")) null else item.getLong("size"))
    }.getOrNull()
}.distinctBy { it.uri }
