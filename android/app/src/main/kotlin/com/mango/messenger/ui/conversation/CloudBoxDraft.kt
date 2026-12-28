package com.mango.messenger.ui.conversation

internal const val CLOUD_BOX_HOME = "https://cloud.mangoecosystem.ru/"
private val publicLink = Regex("""https://cloud\.mangoecosystem\.ru/s/[A-Za-z0-9_-]{16,128}""")

internal fun isCloudBoxLink(value: String) = publicLink.matches(value.trim())

/** Only accept the public link, never a password, a direct download ticket or the account URL. */
internal fun cloudBoxDraft(draft: String, value: String): String? {
    if (!isCloudBoxLink(value)) return null
    val separator = if (draft.isEmpty() || draft.endsWith('\n')) "" else "\n"
    return (draft + separator + value.trim()).takeIf { it.trim().length <= 8192 }
}
