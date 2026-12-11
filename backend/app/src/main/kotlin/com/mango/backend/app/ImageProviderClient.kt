package com.mango.backend.app

import java.net.http.HttpClient
import java.time.Duration

/** Images and model checks must use the same operator-configured OpenAI route as text. */
internal fun imageAiHttpClient(proxyHost: String?, proxyPort: String?): HttpClient =
    HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NEVER)
        .proxy(textAiProxySelector(proxyHost, proxyPort))
        .build()
