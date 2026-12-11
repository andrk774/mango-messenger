package com.mango.backend.app

import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.callerIdentity
import com.mango.backend.common.*
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.json.Json
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import java.time.Duration

fun Route.errorReportRoutes(limiter:RateLimiter){
    authenticate(JWT_AUTH){post("/v1/diagnostics/events"){
        val quota=limiter.acquire("error-report:${callerIdentity().userId}",10,Duration.ofMinutes(1))
        if(!quota.allowed)throw AppException.RateLimited(quota.retryAfterSeconds)
        if(!ErrorReporter.configured())throw AppException.Unavailable("Сбор ошибок не настроен")
        val channel=call.receiveChannel()
        val buffer=ByteArray(8193)
        var size=0
        while(size<buffer.size){
            val read=channel.readAvailable(buffer,size,buffer.size-size)
            if(read<0)break
            size+=read
        }
        if(size>8192)throw AppException.PayloadTooLarge("Отчёт слишком большой")
        val event=runCatching{Json.decodeFromString(CodeErrorEnvelope.serializer(),buffer.decodeToString(0,size))}
            .getOrElse{throw AppException.BadRequest("Некорректные метаданные ошибки")}
        if(!ErrorReporter.validClient(event))throw AppException.BadRequest("Некорректные метаданные ошибки")
        ErrorReporter.send(event.source,event.event);call.respond(HttpStatusCode.NoContent)
    }}
}
