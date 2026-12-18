package com.theoriacodex.sources.http

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason

val Throwable.isRateLimitHold: Boolean
    get() = this is HostUnavailableException && kind == HostOutageKind.RATE_LIMITED ||
        this is SourceAdapterException && reason == SourceFailureReason.RATE_LIMITED
