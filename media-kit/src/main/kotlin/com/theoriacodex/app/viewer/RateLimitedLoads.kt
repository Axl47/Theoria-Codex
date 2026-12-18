@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.theoriacodex.sources.http.isRateLimitHold

val Throwable.answeredTooManyRequests: Boolean
    get() = generateSequence(this) { it.cause }.any {
        it is HttpDataSource.InvalidResponseCodeException && it.responseCode == HTTP_TOO_MANY_REQUESTS || it.isRateLimitHold
    }

internal class StopsAtRateLimit(
    private val delegate: LoadErrorHandlingPolicy = DefaultLoadErrorHandlingPolicy(),
) : LoadErrorHandlingPolicy by delegate {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (loadErrorInfo.exception.answeredTooManyRequests) C.TIME_UNSET else delegate.getRetryDelayMsFor(loadErrorInfo)
}

private const val HTTP_TOO_MANY_REQUESTS = 429
