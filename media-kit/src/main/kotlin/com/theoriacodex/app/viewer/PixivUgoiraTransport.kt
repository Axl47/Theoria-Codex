package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.MediaHttpException
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimitInterceptor.Companion.standingDownWhileHeld
import com.theoriacodex.sources.http.await
import com.theoriacodex.sources.http.holdingRateLimits
import com.theoriacodex.sources.http.isRateLimitHold
import com.theoriacodex.sources.pixiv.PixivTokenCoordinator
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request

internal class PixivUgoiraTransport(
    private val client: OkHttpClient,
    private val tokenCoordinator: PixivTokenCoordinator,
    shownLimits: HostOutageTracker = HostOutageTracker(),
) {
    private val shownClient = client.holdingRateLimits(shownLimits)

    suspend fun fetchMetadata(postId: String, accessToken: String, shown: Boolean): TextResponse {
        val url = "${PIXIV_API_BASE}/v1/ugoira/metadata?illust_id=$postId"
        val standingDown = request(url, ugoiraMetadataHeaders(accessToken)).newBuilder().standingDownWhileHeld().build()
        return (if (shown) shownClient else client).newCall(standingDown).await { response ->
            TextResponse(statusCode = response.code, body = response.body.string(), headers = response.headers.toMultimap())
        }
    }

    private suspend fun downloadZip(url: String, destination: File): Int {
        val temporary = File(destination.parentFile, ".${destination.name}.${System.nanoTime()}.tmp")
        return client.newCall(request(url, UGOIRA_ARCHIVE_HEADERS)).await { response ->
            try {
                if (response.isSuccessful) {
                    copyArchiveResponse(response.body.byteStream(), temporary)
                    publishArchive(temporary, destination)
                }
                response.code
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        }
    }

    suspend fun downloadZipWithRetry(url: String, destination: File) {
        withUgoiraRetry("zip", { status -> status }) { downloadZip(url, destination) }
    }

    suspend fun withUgoiraAuthRetry(request: suspend (accessToken: String) -> TextResponse): TextResponse {
        var tokens = tokenCoordinator.activeTokens()
        var didRefreshAfterAuthFailure = false
        return withUgoiraRetry("metadata", TextResponse::statusCode, refreshAuth = { status ->
            if (didRefreshAfterAuthFailure) throw IOException("Pixiv ugoira metadata request failed ($status)")
            tokens = tokenCoordinator.refreshAfterAuthFailure(tokens)
            didRefreshAfterAuthFailure = true
        }, headersOf = TextResponse::headers) { request(tokens.accessToken) }
    }

    private suspend fun <R> withUgoiraRetry(
        label: String,
        statusOf: (R) -> Int,
        refreshAuth: (suspend (status: Int) -> Unit)? = null,
        headersOf: (R) -> Map<String, List<String>> = { emptyMap() },
        request: suspend () -> R,
    ): R {
        repeat(UGOIRA_NETWORK_MAX_ATTEMPTS) { attempt ->
            val response = try {
                request()
            } catch (error: UnreadableMedia) {
                throw error
            } catch (error: IOException) {
                if (error.isRateLimitHold || attempt >= UGOIRA_NETWORK_MAX_ATTEMPTS - 1) throw error
                delay(ugoiraRetryDelayMs(attempt))
                return@repeat
            }
            val status = statusOf(response)
            when {
                status in 200..299 -> return response

                refreshAuth != null && (status == 401 || status == 403) -> refreshAuth(status)

                isRetryableUgoiraStatus(status) && attempt < UGOIRA_NETWORK_MAX_ATTEMPTS - 1 -> {
                    delay(ugoiraRetryDelayMs(attempt))
                }

                refusesUgoira(status) -> throw MediaRefused("Pixiv ugoira $label request failed ($status)")

                isRetryableUgoiraStatus(status) -> throw MediaHttpException(status, headersOf(response), "Pixiv ugoira $label request failed ($status)")

                else -> throw IOException("Pixiv ugoira $label request failed ($status)")
            }
        }

        throw IOException("Pixiv ugoira $label request failed (retry limit reached)")
    }

    private fun isRetryableUgoiraStatus(statusCode: Int): Boolean {
        return statusCode in 500..599
    }

    private fun copyArchiveResponse(body: InputStream, temporary: File) {
        body.use { input ->
            FileOutputStream(temporary).use { output ->
                val buffer = ByteArray(UGOIRA_DOWNLOAD_BUFFER_BYTES)
                var written = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    written += read
                    if (written > UGOIRA_MAX_COMPRESSED_BYTES) {
                        throw UgoiraArchiveTooLarge()
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun publishArchive(temporary: File, destination: File) {
        if (!temporary.renameTo(destination)) {
            throw IOException("Could not publish Pixiv ugoira archive")
        }
    }

    private fun request(url: String, headers: Map<String, String>): Request = Request.Builder()
        .url(url)
        .apply { headers.forEach { (name, value) -> header(name, value) } }
        .build()
}

internal val UGOIRA_ARCHIVE_HEADERS = mapOf(
    "Referer" to "https://www.pixiv.net/",
    "User-Agent" to "Mozilla/5.0",
)

private fun ugoiraMetadataHeaders(accessToken: String) = UGOIRA_ARCHIVE_HEADERS + ("Authorization" to "Bearer $accessToken")

internal fun refusesUgoira(status: Int): Boolean = status != 401 && status != 403 && refusesMedia(status)

internal fun ugoiraRetryDelayMs(attempt: Int): Long {
    val cappedAttempt = attempt.coerceAtLeast(0).coerceAtMost(6)
    return UGOIRA_RETRY_BASE_DELAY_MS * (1L shl cappedAttempt)
}

data class TextResponse(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, List<String>> = emptyMap(),
)

internal const val UGOIRA_NETWORK_MAX_ATTEMPTS = 3
private const val UGOIRA_RETRY_BASE_DELAY_MS = 350L
private const val PIXIV_API_BASE = "https://app-api.pixiv.net"
private const val UGOIRA_DOWNLOAD_BUFFER_BYTES = 64 * 1024

internal class UgoiraArchiveTooLarge : UnreadableMedia("Pixiv ugoira archive exceeds compressed-byte limit")
