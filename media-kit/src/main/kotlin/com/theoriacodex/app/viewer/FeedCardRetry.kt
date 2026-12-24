@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.graphics.ImageDecoder
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import coil.network.HttpException
import com.theoriacodex.app.media.MediaHttpException
import com.theoriacodex.app.media.UndecodableImageException
import com.theoriacodex.app.media.spool.SpoolFailure
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.adapter.isRateLimitedSourceFailure
import com.theoriacodex.sources.http.retryAfterMs
import java.io.IOException
import kotlinx.coroutines.delay

private const val FIRST_RETRY_MS = 1_000L
private const val FIRST_LIMITED_RETRY_MS = 15_000L
internal const val LONGEST_RETRY_MS = 60_000L
private const val HTTP_TOO_MANY_REQUESTS = 429

private val PASSING_PLAYER_ERRORS = setOf(
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_TIMEOUT,
)

private val PASSING_SOURCE_FAILURES = setOf(SourceFailureReason.RATE_LIMITED, SourceFailureReason.NETWORK, SourceFailureReason.TIMED_OUT)

suspend fun retryingFeedCard(load: suspend (isRetry: Boolean) -> List<Throwable>) {
    var failures = 0
    while (true) {
        delay(load(failures > 0).feedCardRetryDelayMs(failures) ?: return)
        failures += 1
    }
}

fun List<Throwable>.feedCardRetryDelayMs(earlierFailures: Int): Long? = mapNotNull { it.feedCardRetryDelayMs(earlierFailures) }.maxOrNull()

fun Throwable.feedCardRetryDelayMs(earlierFailures: Int, nowMs: Long = System.currentTimeMillis()): Long? {
    val causes = generateSequence(this, Throwable::cause).toList()
    if (!causes.mayPass()) return null
    val hostDelayMs = causes.firstNotNullOfOrNull { it.httpHeaders()?.retryAfterMs(nowMs) }
    val limited = hostDelayMs == null && causes.any { it.isRateLimitedSourceFailure || it.httpStatus() == HTTP_TOO_MANY_REQUESTS }
    var delayMs = if (limited) FIRST_LIMITED_RETRY_MS else FIRST_RETRY_MS
    repeat(earlierFailures) { delayMs = (delayMs * 2).coerceAtMost(LONGEST_RETRY_MS) }
    return maxOf(delayMs, hostDelayMs ?: 0L)
}

private fun List<Throwable>.mayPass(): Boolean {
    val status = firstNotNullOfOrNull { it.httpStatus() }
    if (status != null) return !refusesMedia(status)
    val playerError = firstNotNullOfOrNull { it as? PlaybackException }
    if (playerError != null) return playerError.errorCode in PASSING_PLAYER_ERRORS || isRetryableDecoderError(playerError.errorCode)
    val sourceFailure = firstNotNullOfOrNull { it as? SourceAdapterException }
    if (sourceFailure != null) return sourceFailure.reason in PASSING_SOURCE_FAILURES
    return any { it is IOException } && none { it.isFinal }
}

private val Throwable.isFinal: Boolean
    get() = when (this) {
        is UnreadableMedia, is MediaRefused, is SpoolFailure.TooLarge,
        is UndecodableImageException, is ImageDecoder.DecodeException, is UgoiraArchiveDamaged,
        -> true
        else -> false
    }

private fun Throwable.httpStatus(): Int? = when (this) {
    is HttpDataSource.InvalidResponseCodeException -> responseCode
    is HttpException -> response.code
    is SpoolFailure.Http -> code
    is MediaHttpException -> code
    else -> null
}

private fun Throwable.httpHeaders(): Map<String, List<String>>? = when (this) {
    is HttpDataSource.InvalidResponseCodeException -> headerFields
    is HttpException -> response.headers.toMultimap()
    is SpoolFailure.Http -> headers
    is MediaHttpException -> headers
    else -> null
}
