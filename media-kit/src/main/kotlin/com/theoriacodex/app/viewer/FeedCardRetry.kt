@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import coil.network.HttpException
import com.theoriacodex.app.media.spool.SpoolFailure
import com.theoriacodex.sources.http.retryAfterMs
import java.io.IOException
import kotlinx.coroutines.delay

private const val FIRST_RETRY_MS = 1_000L
private const val LONGEST_RETRY_MS = 15_000L

private val PASSING_PLAYER_ERRORS = setOf(
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_TIMEOUT,
)

suspend fun retryingFeedCard(load: suspend () -> List<Throwable>) {
    var failures = 0
    while (true) {
        delay(load().feedCardRetryDelayMs(failures) ?: return)
        failures += 1
    }
}

fun List<Throwable>.feedCardRetryDelayMs(earlierFailures: Int): Long? = mapNotNull { it.feedCardRetryDelayMs(earlierFailures) }.minOrNull()

fun Throwable.feedCardRetryDelayMs(earlierFailures: Int, nowMs: Long = System.currentTimeMillis()): Long? {
    val causes = generateSequence(this, Throwable::cause).toList()
    if (!causes.mayPass()) return null
    var delayMs = FIRST_RETRY_MS
    repeat(earlierFailures) { delayMs = (delayMs * 2).coerceAtMost(LONGEST_RETRY_MS) }
    return maxOf(delayMs, causes.firstNotNullOfOrNull { it.httpHeaders()?.retryAfterMs(nowMs) } ?: 0L)
}

private fun List<Throwable>.mayPass(): Boolean {
    val status = firstNotNullOfOrNull { it.httpStatus() }
    if (status != null) return !refusesMedia(status)
    val playerError = firstNotNullOfOrNull { it as? PlaybackException }
    if (playerError != null) return playerError.errorCode in PASSING_PLAYER_ERRORS || isRetryableDecoderError(playerError.errorCode)
    return any { it is IOException } && none { it is UnreadableMedia || it is MediaRefused || it is SpoolFailure.TooLarge }
}

private fun Throwable.httpStatus(): Int? = when (this) {
    is HttpDataSource.InvalidResponseCodeException -> responseCode
    is HttpException -> response.code
    is SpoolFailure.Http -> code
    else -> null
}

private fun Throwable.httpHeaders(): Map<String, List<String>>? = when (this) {
    is HttpDataSource.InvalidResponseCodeException -> headerFields
    is HttpException -> response.headers.toMultimap()
    else -> null
}
