package com.mango.core.network.e2ee

import com.mango.core.network.api.BlobTransferApi
import io.mockk.*
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

class E2eeBindingErrorTest {
    private val api=mockk<E2eeApi>()
    private val remote=E2eeRemoteDataSource(api,mockk<BlobTransferApi>())

    @Test fun onlyBoundedTypedForbiddenResponseRequestsRebinding()=runTest {
        val typed="""{"code":"E2EE_SESSION_BINDING_REQUIRED","message":"untrusted error detail"}"""
        for((status,body,expected) in listOf(
            Triple(403,typed,true),
            Triple(401,typed,false),
            Triple(429,typed,false),
            Triple(403,"""{"code":"FORBIDDEN","message":"E2EE_SESSION_BINDING_REQUIRED"}""",false),
            Triple(403,"<html>proxy error</html>",false),
            Triple(403,typed+" ".repeat(4096),false),
        )) {
            coEvery { api.status("chat","device") } returns Response.error(status,body.toResponseBody("application/json".toMediaType()))
            val failure=runCatching {remote.status("chat","device")}.exceptionOrNull()
            assertTrue(failure is E2eeHttpException)
            failure as E2eeHttpException
            assertEquals(status,failure.status)
            assertEquals(expected,failure.bindingRequired)
            assertFalse(failure.message.orEmpty().contains("untrusted error detail"))
        }
    }
}
