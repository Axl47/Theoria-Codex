@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.theoriacodex.sources.http.retryAfterMs

val Throwable.answeredTooManyRequests: Boolean
    get() = tooManyRequests() != null

private fun Throwable.tooManyRequests(): HttpDataSource.InvalidResponseCodeException? =
    generateSequence(this) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull { it.responseCode == HTTP_TOO_MANY_REQUESTS }

internal class StopsAtRateLimit(
    private val delegate: LoadErrorHandlingPolicy = DefaultLoadErrorHandlingPolicy(),
    private val now: () -> Long = System::currentTimeMillis,
) : LoadErrorHandlingPolicy by delegate {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val limited = loadErrorInfo.exception.tooManyRequests() ?: return delegate.getRetryDelayMsFor(loadErrorInfo)
        if (loadErrorInfo.errorCount > 1) return C.TIME_UNSET
        val wait = limited.headerFields.retryAfterMs(now()) ?: BURST_RETRY_MS
        return if (wait <= LONGEST_BURST_RETRY_MS) wait else C.TIME_UNSET
    }
}

private const val HTTP_TOO_MANY_REQUESTS = 429
private const val BURST_RETRY_MS = 1_000L
internal const val LONGEST_BURST_RETRY_MS = 3_000L
