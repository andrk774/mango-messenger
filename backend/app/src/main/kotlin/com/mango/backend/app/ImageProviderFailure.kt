package com.mango.backend.app

import com.mango.backend.common.AppException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Never forward provider messages: they can contain account or request details. */
internal fun imageProviderFailure(status: Int, body: ByteArray): AppException.Unavailable {
    val code = if (body.size <= 16_384) runCatching {
        Json.parseToJsonElement(body.toString(Charsets.UTF_8)).jsonObject["error"]
            ?.jsonObject?.get("code")?.jsonPrimitive?.contentOrNull
    }.getOrNull() else null
    val message = when {
        code == "unsupported_country_region_territory" ->
            "Провайдер ИИ не поддерживает регион сервера. Обратитесь к администратору для подключения доступного сервиса генерации."
        code in setOf("insufficient_quota", "billing_hard_limit_reached", "billing_limit_user_error") ->
            "У провайдера ИИ закончился доступный лимит генерации. Администратору нужно проверить оплату и лимиты сервиса."
        status == 401 || code == "invalid_api_key" ->
            "Провайдер ИИ отклонил ключ доступа. Администратору нужно проверить настройки генерации."
        code == "model_not_found" ->
            "Выбранная модель генерации недоступна. Администратору нужно проверить модель и права доступа."
        status == 429 -> "Провайдер ИИ временно ограничил запросы. Попробуйте создать изображение позже."
        else -> "ИИ не создал изображение. Проверьте лимит и настройки сервиса"
    }
    return AppException.Unavailable(message)
}
