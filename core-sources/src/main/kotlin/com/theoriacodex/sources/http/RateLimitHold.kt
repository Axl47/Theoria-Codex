package com.theoriacodex.sources.http

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason

val Throwable.isRateLimitHold: Boolean
    get() = generateSequence(this) { it.cause }.any {
        it is HostUnavailableException && it.kind == HostOutageKind.RATE_LIMITED ||
            it is SourceAdapterException && it.reason == SourceFailureReason.RATE_LIMITED
    }
