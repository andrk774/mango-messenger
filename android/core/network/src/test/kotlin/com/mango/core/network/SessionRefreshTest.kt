package com.mango.core.network

import com.mango.core.common.Logger
import com.mango.core.common.MutableTimeProvider
import com.mango.core.network.api.AuthApi
import com.mango.core.network.auth.SessionManager
import com.mango.core.network.auth.TokenAuthenticator
import com.mango.core.network.dto.TokenPairDto
import com.mango.core.security.AuthTokens
import com.mango.core.security.TokenStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Test
import java.time.Instant
import javax.inject.Provider
import kotlin.test.assertEquals

class SessionRefreshTest {
    @Test
    fun `refresh completes when every authenticated request slot awaits authentication`() {
        val server = mockwebserver3.MockWebServer()
        val arrived = java.util.concurrent.CountDownLatch(5)
        val refreshes = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): mockwebserver3.MockResponse {
                if (request.url.encodedPath == "/v1/auth/refresh") {
                    refreshes.incrementAndGet()
                    return mockwebserver3.MockResponse.Builder().setHeader("Content-Type", "application/json")
                        .body("""{"accessToken":"new","accessExpiresAt":"2030-01-01T00:00:00Z","refreshToken":"refresh-new","refreshExpiresAt":"2031-01-01T00:00:00Z"}""").build()
                }
                if (request.headers["Authorization"] == "Bearer old") {
                    arrived.countDown()
                    arrived.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    return mockwebserver3.MockResponse.Builder().code(401).build()
                }
                return mockwebserver3.MockResponse.Builder().body("ok").build()
            }
        }
        server.start()
        val logger = mockk<Logger>(relaxed = true)
        val config = com.mango.core.network.di.ServerConfig(server.url("/").toString())
        val module = com.mango.core.network.di.NetworkModule
        val base = module.provideBaseClient(logger, config)
        val api = module.provideRefreshRetrofit(base, config, NetworkJson).create(AuthApi::class.java)
        val store = Store()
        val manager = SessionManager(store, Provider { api }, MutableTimeProvider(Instant.EPOCH), logger)
        val client = module.provideAuthenticatedClient(base, com.mango.core.network.auth.AuthInterceptor(manager), TokenAuthenticator(manager, logger))
        val completed = java.util.concurrent.CountDownLatch(5)
        val successes = java.util.concurrent.atomic.AtomicInteger()
        try {
            repeat(5) {
                client.newCall(Request.Builder().url(server.url("/v1/users/me")).build()).enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) { completed.countDown() }
                    override fun onResponse(call: okhttp3.Call, response: Response) {
                        response.use { if (it.isSuccessful) successes.incrementAndGet() }
                        completed.countDown()
                    }
                })
            }
            kotlin.test.assertTrue(completed.await(15, java.util.concurrent.TimeUnit.SECONDS), "Refresh deadlocked behind authenticated requests")
            assertEquals(5, successes.get())
            assertEquals(1, refreshes.get())
        } finally {
            client.dispatcher.cancelAll()
            base.dispatcher.cancelAll()
            server.close()
            client.dispatcher.executorService.shutdownNow()
            base.dispatcher.executorService.shutdownNow()
        }
    }

    private class Store : TokenStore {
        override val tokens = MutableStateFlow<AuthTokens?>(AuthTokens("old", "refresh-old", 3_600_000))
        override suspend fun save(tokens: AuthTokens) { this.tokens.value = tokens }
        override suspend fun load() = tokens.value
        override suspend fun clear() { tokens.value = null }
    }

    @Test
    fun `401 refreshes rejected token despite slow clock and reuses concurrent refresh result`() {
        val store = Store()
        val api = mockk<AuthApi>()
        val logger = mockk<Logger>(relaxed = true)
        coEvery { api.refresh(any()) } returns retrofit2.Response.success(
            TokenPairDto("new", Instant.ofEpochMilli(7_200_000), "refresh-new", Instant.ofEpochMilli(9_000_000)),
        )
        val manager = SessionManager(store, Provider { api }, MutableTimeProvider(Instant.EPOCH), logger)
        val authenticator = TokenAuthenticator(manager, logger)
        val rejected = Response.Builder().request(
            Request.Builder().url("https://example.test/v1/users/me").header("Authorization", "Bearer old").build(),
        ).protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized").build()
        assertEquals("Bearer new", authenticator.authenticate(null, rejected)?.header("Authorization"))
        assertEquals("Bearer new", authenticator.authenticate(null, rejected)?.header("Authorization"))
        coVerify(exactly = 1) { api.refresh(any()) }
    }
}
