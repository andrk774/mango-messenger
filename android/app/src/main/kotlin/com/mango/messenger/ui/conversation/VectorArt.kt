package com.mango.messenger.ui.conversation

import java.security.MessageDigest

// The wire format remains a regular GIF. Only byte-identical copies of these
// three exports get vector playback. Never parse a sender-supplied Lottie file.
internal enum class VectorArt(
    val id: String, val label: String, val emoji: String, val byteCount: Int, val sha256: String,
) {
    Cat("cat", "Привет!", "🐱", 113945, "ece201dba11075fd60257579b785c132703bdef3c126f135790f89bf44f95371"),
    Heart("heart", "Люблю", "❤️", 74651, "56095ce9429bf7b754c33bbca7f7db5f7e646e66cbc970a409e94212fdac6982"),
    Gift("gift", "Сюрприз", "🎁", 98946, "cd47c7c3df0664f7505bf4453fba9d0954737d403123237e3499fadf7f864652");

    companion object {
        fun identify(bytes: ByteArray): VectorArt? {
            val candidate = entries.firstOrNull { it.byteCount == bytes.size } ?: return null
            return candidate.takeIf { MessageDigest.getInstance("SHA-256").digest(bytes).toHexString() == it.sha256 }
        }
    }
}
