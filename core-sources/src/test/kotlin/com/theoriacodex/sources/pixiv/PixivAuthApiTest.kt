package com.theoriacodex.sources.pixiv

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.sources.http.DefaultSourceHttpClient
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PixivAuthApiTest {
    @Test
    fun `authorization url defaults to pixiv app flow parameters`() {
        val authApi = PixivAuthApi(httpClient = FakeHttpClient())

        val url = authApi.buildAuthorizationUrl(codeChallenge = "challenge-1")

        assertTrue(url.startsWith("https://app-api.pixiv.net/web/v1/login?"))
        assertTrue(url.contains("code_challenge=challenge-1"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("client=pixiv-android"))
        assertFalse(url.contains("redirect_uri="))
    }

    @Test
    fun `exchange parses tokens and computes expiry`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextPostResponse = SourceHttpResponse(
                statusCode = 200,
                body = """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
            )
        }
        val authApi = PixivAuthApi(
            httpClient = httpClient,
            clock = { 1_000L },
        )

        val tokens = authApi.exchangeAuthorizationCode(
            code = "code-1",
            codeVerifier = "verifier-1",
            redirectUri = DEFAULT_PIXIV_REDIRECT_URI,
        )

        assertEquals("a", tokens.accessToken)
        assertEquals("r", tokens.refreshToken)
        assertEquals(3_601_000L, tokens.expiresAtEpochMs)
        assertNotNull(httpClient.lastPost)
        assertEquals(
            DEFAULT_PIXIV_REDIRECT_URI,
            requireNotNull(httpClient.lastPost).form["redirect_uri"],
        )
    }

    @Test
    fun `refresh maps unauthorized to auth expired failure`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextPostResponse = SourceHttpResponse(statusCode = 401, body = """{"error":"invalid_grant"}""")
        }
        val authApi = PixivAuthApi(httpClient = httpClient)

        val failure = runCatching { authApi.refresh("refresh-token") }.exceptionOrNull()

        require(failure is SourceAdapterException)
        assertEquals(SourceFailureReason.AUTH_EXPIRED, failure.reason)
    }

    @Test
    fun `token transport failures become typed network failures`() = runTest {
        val expected = IOException("offline")
        val authApi = PixivAuthApi(
            httpClient = object : SourceHttpClient {
                override suspend fun get(
                    url: String,
                    query: Map<String, String>,
                    headers: Map<String, String>,
                ): SourceHttpResponse = error("unused")

                override suspend fun postForm(
                    url: String,
                    form: Map<String, String>,
                    headers: Map<String, String>,
                ): SourceHttpResponse {
                    throw expected
                }
            },
        )

        val failure = runCatching { authApi.refresh("refresh-token") }.exceptionOrNull()

        require(failure is SourceAdapterException)
        assertEquals(SourceFailureReason.NETWORK, failure.reason)
        assertTrue(failure.cause === expected)
    }

    @Test
    fun `a code exchange that times out or meets a bad gateway is not replayed into an auth refusal (ADR 0051)`() = runTest {
        val firstAnswers = listOf<(Interceptor.Chain) -> Response>(
            { throw SocketTimeoutException("read timed out") },
            { chain -> chain.respond(502, "") },
        )
        for (firstAnswer in firstAnswers) {
            val attempts = AtomicInteger()
            val transport = OkHttpClient.Builder().addInterceptor { chain ->
                if (attempts.incrementAndGet() == 1) firstAnswer(chain) else chain.respond(400, """{"error":"invalid_grant"}""")
            }.build()
            val authApi = PixivAuthApi(DefaultSourceHttpClient(retryBaseDelayMs = 0L, okHttpClient = transport))

            val failure = runCatching {
                authApi.exchangeAuthorizationCode(code = "code-1", codeVerifier = "verifier-1", redirectUri = DEFAULT_PIXIV_REDIRECT_URI)
            }.exceptionOrNull()

            require(failure is SourceAdapterException) { "$failure" }
            assertEquals(SourceFailureReason.NETWORK, failure.reason)
            assertEquals(1, attempts.get())
        }
    }

    @Test
    fun `token fields are read as text and a number whatever their JSON type`() = runTest {
        val tokens = refreshAnswering(
            "\uFEFF" + """{"access_token":5,"refresh_token":true,"expires_in":" 3600 ","user":{"id":"7"},"scope":null}""",
        )

        assertEquals("5", tokens.accessToken)
        assertEquals("true", tokens.refreshToken)
        assertEquals(3_600_000L, tokens.expiresAtEpochMs)
        assertEquals(1_900L * 1_000L, refreshAnswering(answer(expiresIn = "1900.7")).expiresAtEpochMs)
    }

    @Test
    fun `an answer without usable tokens is a parse failure, not a sign out`() = runTest {
        val bodies = listOf(
            "",
            "null",
            "[]",
            "<html>Just a moment</html>",
            "{",
            """{"refresh_token":"r","expires_in":1}""",
            """{"access_token":" ","refresh_token":"r","expires_in":1}""",
            """{"access_token":null,"refresh_token":"r","expires_in":1}""",
            """{"access_token":{},"refresh_token":"r","expires_in":1}""",
            answer(expiresIn = "null"),
            answer(expiresIn = "true"),
            answer(expiresIn = "\"soon\""),
        )
        bodies.forEach { body ->
            val failure = runCatching { refreshAnswering(body) }.exceptionOrNull()

            require(failure is SourceAdapterException) { "$body gave $failure" }
            assertEquals(body, SourceFailureReason.PARSE, failure.reason)
        }
    }

    private fun answer(expiresIn: String) = """{"access_token":"a","refresh_token":"r","expires_in":$expiresIn}"""

    private suspend fun refreshAnswering(body: String) = PixivAuthApi(
        httpClient = FakeHttpClient().apply { nextPostResponse = SourceHttpResponse(statusCode = 200, body = body) },
        clock = { 0L },
    ).refresh("refresh-token")

    private fun Interceptor.Chain.respond(code: Int, body: String): Response = Response.Builder()
        .request(request())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("status $code")
        .body(body.toResponseBody())
        .build()
}
