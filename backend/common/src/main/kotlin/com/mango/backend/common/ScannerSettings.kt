package com.mango.backend.common

import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class ScannerSelection(val target: String, val timeout: Int)

class ScannerSettings(
    root: String,
    connected: Boolean,
    env: (String) -> String? = System::getenv,
) {
    val shared = connected || env("MANGO_ANTIVIRUS_SCOPE") == "shared"
    val disabled = env("MANGO_ANTIVIRUS_MODE") == "disabled"
    private val path = Path.of(root, ".clamav", "selection.json")
    private val host = env("MANGO_ANTIVIRUS_HOST")?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (shared) "mango-antivirus" else "127.0.0.1"
    private val port = env("MANGO_ANTIVIRUS_PORT") ?: "3310"
    private val default = ScannerSelection("$host:$port", 45)
    private val targets = if (shared) listOf(default.target) else
        (listOf(default.target) + env("MANGO_ANTIVIRUS_TARGETS").orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }).distinct()
    private fun valid(s: ScannerSelection): Boolean {
        val address = s.target.substringBeforeLast(':', "")
        val p = s.target.substringAfterLast(':').toIntOrNull() ?: return false
        return s.target in targets && s.timeout in 5..180 && p in 1..65535 &&
            address.isNotBlank() && address.none { it.isWhitespace() || it == '/' || it == '@' }
    }

    fun current(): ScannerSelection {
        val selection = if (shared) default else try {
            kotlinx.serialization.json.Json.decodeFromString(ScannerSelection.serializer(), Files.readString(path))
        } catch (_: NoSuchFileException) { default }
        catch (_: Exception) { throw AppException.Unavailable("Ошибка чтения настроек ClamAV") }
        if (!valid(selection)) throw AppException.Unavailable("Проверьте настройки ClamAV")
        return selection
    }

    fun info(): JsonObject = buildJsonObject {
        put("shared", shared)
        put("disabled", disabled)
        if (!shared) {
            val value = runCatching { current() }.getOrNull()
            put("invalid", value == null)
            put("target", (value ?: default).target)
            put("timeout", (value ?: default).timeout)
            put("targets", buildJsonArray { targets.forEach { add(it) } })
        }
    }

    fun probe(selection: ScannerSelection?): ScannerSelection {
        if (disabled) throw AppException.Unavailable("Проверка отключена в конфигурации сервера")
        if (shared && selection != null) throw AppException.Forbidden("Управление через Mango ID")
        val s = selection ?: current()
        validate(s)
        val sample = "ClamAV connection test".toByteArray()
        sample.inputStream().use {
            Antivirus.scanAt(it, sample.size.toLong(), s.target.substringBeforeLast(':'), s.target.substringAfterLast(':').toInt(), 5000)
        }
        return s
    }

    private fun validate(s: ScannerSelection) {
        if (!valid(s)) throw AppException.Validation(mapOf("antivirus" to "Выберите разрешённый адрес и время от 5 до 180 секунд"))
    }

    fun save(s: ScannerSelection) {
        if (shared) throw AppException.Forbidden("Управление через Mango ID")
        validate(s)
        try {
            Files.createDirectories(path.parent)
            val temp = Files.createTempFile(path.parent,"selection-", ".tmp")
            try {
                Files.writeString(temp, kotlinx.serialization.json.Json.encodeToString(ScannerSelection.serializer(), s))
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { Files.deleteIfExists(temp) }
        } catch (_: Exception) { throw AppException.Unavailable("Не удалось сохранить настройки ClamAV") }
    }
}
