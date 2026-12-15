package com.theoriacodex.app.viewer

import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.http.await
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
) {
    suspend fun fetchMetadata(postId: String, accessToken: String): TextResponse {
        val url = "${PIXIV_API_BASE}/v1/ugoira/metadata?illust_id=$postId"
        return client.newCall(request(url, accessToken)).await { response ->
            TextResponse(statusCode = response.code, body = response.body.string())
        }
    }

    suspend fun downloadZip(
        url: String,
        accessToken: String,
        destination: File,
    ): BinaryResponse {
        val temporary = File(destination.parentFile, ".${destination.name}.${System.nanoTime()}.tmp")
        return client.newCall(request(url, accessToken)).await { response ->
            try {
                if (response.isSuccessful) {
                    copyArchiveResponse(response.body.byteStream(), temporary)
                    publishArchive(temporary, destination)
                }
                BinaryResponse(statusCode = response.code)
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        }
    }

    suspend fun downloadZipWithRetry(
        url: String,
        initialTokens: PixivAuthTokens,
        destination: File,
    ) {
        withUgoiraAuthRetry("zip", initialTokens, BinaryResponse::statusCode) { accessToken ->
            downloadZip(url, accessToken, destination)
        }
    }

    suspend fun <R> withUgoiraAuthRetry(
        label: String,
        initialTokens: PixivAuthTokens,
        statusOf: (R) -> Int,
        request: suspend (accessToken: String) -> R,
    ): Pair<R, PixivAuthTokens> {
        var tokens = initialTokens
        var didRefreshAfterAuthFailure = false

        repeat(UGOIRA_NETWORK_MAX_ATTEMPTS) { attempt ->
            val response = try {
                request(tokens.accessToken)
            } catch (error: UnreadableMedia) {
                throw error
            } catch (error: IOException) {
                if (attempt >= UGOIRA_NETWORK_MAX_ATTEMPTS - 1) throw error
                delay(ugoiraRetryDelayMs(attempt))
                return@repeat
            }
            val status = statusOf(response)
            when {
                status in 200..299 -> return response to tokens

                status == 401 || status == 403 -> {
                    if (didRefreshAfterAuthFailure) throw IOException("Pixiv ugoira $label request failed ($status)")
                    tokens = tokenCoordinator.refreshAfterAuthFailure(tokens)
                    didRefreshAfterAuthFailure = true
                }

                isRetryableUgoiraStatus(status) && attempt < UGOIRA_NETWORK_MAX_ATTEMPTS - 1 -> {
                    delay(ugoiraRetryDelayMs(attempt))
                }

                refusesMedia(status) -> throw MediaRefused("Pixiv ugoira $label request failed ($status)")

                else -> throw IOException("Pixiv ugoira $label request failed ($status)")
            }
        }

        throw IOException("Pixiv ugoira $label request failed (retry limit reached)")
    }

    suspend fun tokensAfterAuthFailure(current: PixivAuthTokens?, refreshed: Boolean, status: Int): PixivAuthTokens = when {
        current == null -> tokenCoordinator.activeTokens()
        refreshed -> throw IOException("Pixiv ugoira zip request failed ($status)")
        else -> tokenCoordinator.refreshAfterAuthFailure(current)
    }

    private fun isRetryableUgoiraStatus(statusCode: Int): Boolean {
        return statusCode == 429 || statusCode in 500..599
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

    private fun request(url: String, accessToken: String): Request = Request.Builder()
        .url(url)
        .apply { ugoiraRequestHeaders(accessToken).forEach { (name, value) -> header(name, value) } }
        .build()
}

internal fun ugoiraRequestHeaders(accessToken: String): Map<String, String> = mapOf(
    UGOIRA_AUTHORIZATION_HEADER to "Bearer $accessToken",
    "Referer" to "https://www.pixiv.net/",
    "User-Agent" to "Mozilla/5.0",
)

internal const val UGOIRA_AUTHORIZATION_HEADER = "Authorization"

internal fun ugoiraRetryDelayMs(attempt: Int): Long {
    val cappedAttempt = attempt.coerceAtLeast(0).coerceAtMost(6)
    return UGOIRA_RETRY_BASE_DELAY_MS * (1L shl cappedAttempt)
}

data class TextResponse(
    val statusCode: Int,
    val body: String,
)

data class BinaryResponse(
    val statusCode: Int,
)

internal const val UGOIRA_NETWORK_MAX_ATTEMPTS = 3
private const val UGOIRA_RETRY_BASE_DELAY_MS = 350L
private const val PIXIV_API_BASE = "https://app-api.pixiv.net"
private const val UGOIRA_DOWNLOAD_BUFFER_BYTES = 64 * 1024

internal class UgoiraArchiveTooLarge : UnreadableMedia("Pixiv ugoira archive exceeds compressed-byte limit")
