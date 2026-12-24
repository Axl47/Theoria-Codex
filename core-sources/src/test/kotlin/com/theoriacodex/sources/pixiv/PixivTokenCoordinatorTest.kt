package com.theoriacodex.sources.pixiv

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.credentials.SessionBoundSourceCredentials
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Test

class PixivTokenCoordinatorTest {
    @Test
    fun `concurrent expired-token callers perform one refresh and share persisted winner`() = runTest {
        val expired = tokens("old", expiresAt = 1L)
        val refreshed = tokens("new", expiresAt = 1_000_000L)
        val credentials = FakeCredentials(expired)
        var refreshCount = 0
        val coordinator = PixivTokenCoordinator(
            credentialsProvider = SessionBoundSourceCredentials(credentials),
            authApi = PixivAuthApi(UnusedHttpClient),
            clock = { 100_000L },
            refresh = {
                refreshCount += 1
                refreshed
            },
        )

        val results = List(8) { async { coordinator.activeTokens() } }.awaitAll()

        assertEquals(List(8) { refreshed }, results)
        assertEquals(1, refreshCount)
        assertEquals(refreshed, credentials.pixiv)
    }

    @Test
    fun `auth failure reuses token persisted by concurrent winner (ADR 0046)`() = runTest {
        val failed = tokens("failed", expiresAt = 1_000_000L)
        val winner = tokens("winner", expiresAt = 2_000_000L)
        val credentials = FakeCredentials(failed)
        val refreshCalls = AtomicInteger()
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val coordinator = PixivTokenCoordinator(
            credentialsProvider = SessionBoundSourceCredentials(credentials),
            authApi = PixivAuthApi(UnusedHttpClient),
            clock = { 100_000L },
            refresh = {
                if (refreshCalls.incrementAndGet() == 1) {
                    firstEntered.complete(Unit)
                    withTimeoutOrNull(SECOND_CALLER_GRACE_MS) { secondEntered.await() }
                } else {
                    secondEntered.complete(Unit)
                }
                winner
            },
        )

        val first = async { runCatching { coordinator.refreshAfterAuthFailure(failed) } }
        firstEntered.await()
        val second = async { runCatching { coordinator.refreshAfterAuthFailure(failed) } }

        val results = listOf(first, second).map { it.await() }

        assertEquals(1, refreshCalls.get())
        assertEquals(listOf(winner, winner), results.map { it.getOrThrow() })
        assertEquals(winner, credentials.pixiv)
    }

    @Test
    fun `a provider that cannot commit refreshes fails the refresh instead of using its tokens (ADR 0046)`() = runTest {
        val expired = tokens("old", expiresAt = 1L)
        val credentials = FakeCredentials(expired)
        val coordinator = PixivTokenCoordinator(
            credentialsProvider = credentials,
            authApi = PixivAuthApi(UnusedHttpClient),
            clock = { 100_000L },
            refresh = { tokens("new", expiresAt = 1_000_000L) },
        )

        val failure = runCatching { coordinator.activeTokens() }.exceptionOrNull()

        assertEquals(SourceFailureReason.AUTH_REQUIRED, (failure as? SourceAdapterException)?.reason)
        assertEquals(expired, credentials.pixiv)
    }

    @Test
    fun `no refresh answer except Pixiv refusing the token touches the stored sign-in (ADR 0046)`() = runTest {
        val blockPage = "<!DOCTYPE html><html><title>Attention Required!</title></html>"
        val answers = listOf(400, 401, 403, 404, 500).flatMap { status -> listOf(status to blockPage, status to "") } + listOf(
            400 to """{"has_error":true,"errors":{"system":{"message":"Invalid client","code":1}},"error":"invalid_client"}""",
            400 to """["invalid_grant"]""",
            200 to """{"error":"invalid_grant"}""",
            503 to """{"error":"invalid_grant"}""",
            403 to """{"error":{"user_message":"","message":"Rate Limit"}}""",
            200 to blockPage,
            200 to "",
            200 to "null",
            200 to "[]",
            200 to "{}",
            200 to """{"has_error":true}""",
            200 to """{"access_token":"new","refresh_token":"new-refresh","expires_in":3600""",
            200 to """{"access_token":"new","refresh_token":"new-refresh","expires_in":3600}<html>""",
            200 to """{"response":{"access_token":"new","refresh_token":"new-refresh","expires_in":3600}}""",
        ) + listOf("access_token", "refresh_token", "expires_in").flatMap { field ->
            listOf("absent", "null", "\"\"", "\" \"", "true", "{}", "[\"new\"]").map { value -> 200 to refreshAnswer(field to value) }
        } + listOf("access_token", "refresh_token").flatMap { field ->
            listOf("123", "NULL").map { value -> 200 to refreshAnswer(field to value) }
        }
        val calls = listOf<suspend (PixivTokenCoordinator, PixivAuthTokens) -> PixivAuthTokens>(
            { coordinator, _ -> coordinator.activeTokens() },
            { coordinator, stored -> coordinator.refreshAfterAuthFailure(stored) },
        )

        val lost = answers.flatMap { (status, body) ->
            calls.mapIndexedNotNull { call, ask ->
                val stored = tokens("old", expiresAt = 1L)
                val credentials = FakeCredentials(stored)
                val failure = runCatching { ask(coordinatorAnswering(credentials, status, body), stored) }.exceptionOrNull()
                "call $call: $status $body".takeIf { failure !is SourceAdapterException || credentials.pixiv != stored }
            }
        }

        assertEquals(emptyList<String>(), lost)
    }

    @Test
    fun `a page that blocks the refresh is a failure to try again, not a missing account (ADR 0046)`() = runTest {
        val reasons = listOf(400, 401, 403).map { status ->
            val coordinator = coordinatorAnswering(FakeCredentials(tokens("old", expiresAt = 1L)), status, "<html></html>")
            (runCatching { coordinator.activeTokens() }.exceptionOrNull() as? SourceAdapterException)?.reason
        }

        assertEquals(List(3) { SourceFailureReason.BLOCKED }, reasons)
    }

    @Test
    fun `a refresh token Pixiv refuses ends the sign-in, and a usable answer replaces it (ADR 0046)`() = runTest {
        val refused = FakeCredentials(tokens("old", expiresAt = 1L))
        val body = """{"has_error":true,"errors":{"system":{"message":"Invalid refresh token","code":1508}},"error":"invalid_grant"}"""
        val failure = runCatching { coordinatorAnswering(refused, 400, body).activeTokens() }.exceptionOrNull()

        assertEquals(SourceFailureReason.AUTH_EXPIRED, (failure as? SourceAdapterException)?.reason)
        assertEquals(null, refused.pixiv)

        val renewed = FakeCredentials(tokens("old", expiresAt = 1L))
        coordinatorAnswering(renewed, 200, refreshAnswer()).activeTokens()
        assertEquals(PixivAuthTokens("new", "new-refresh", 3_700_000L), renewed.pixiv)
    }

    private fun refreshAnswer(changed: Pair<String, String>? = null): String =
        (mapOf("access_token" to "\"new\"", "refresh_token" to "\"new-refresh\"", "expires_in" to "3600") + listOfNotNull(changed))
            .filterValues { it != "absent" }
            .entries.joinToString(",", "{", "}") { (name, value) -> "\"$name\":$value" }

    private fun coordinatorAnswering(credentials: SourceCredentialsProvider, status: Int, body: String) = PixivTokenCoordinator(
        credentialsProvider = SessionBoundSourceCredentials(credentials),
        authApi = PixivAuthApi(httpClient = AnsweringHttpClient(status, body), clock = { 100_000L }),
        clock = { 100_000L },
    )

    private fun tokens(access: String, expiresAt: Long) = PixivAuthTokens(
        accessToken = access,
        refreshToken = "refresh-$access",
        expiresAtEpochMs = expiresAt,
    )

    private class FakeCredentials(
        var pixiv: PixivAuthTokens?,
    ) : SourceCredentialsProvider {
        override suspend fun getPixivTokens(): PixivAuthTokens? = pixiv
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) {
            pixiv = tokens
        }
        override suspend fun clearPixivTokens() {
            pixiv = null
        }
    }

    private companion object {
        const val SECOND_CALLER_GRACE_MS = 2_000L
    }

    private class AnsweringHttpClient(private val status: Int, private val body: String) : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse = error("unused")

        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            SourceHttpResponse(statusCode = status, body = body)
    }

    private object UnusedHttpClient : SourceHttpClient {
        override suspend fun get(
            url: String,
            query: Map<String, String>,
            headers: Map<String, String>,
        ): SourceHttpResponse = error("HTTP is not used by the injected refresh function")

        override suspend fun postForm(
            url: String,
            form: Map<String, String>,
            headers: Map<String, String>,
        ): SourceHttpResponse = error("HTTP is not used by the injected refresh function")
    }
}
