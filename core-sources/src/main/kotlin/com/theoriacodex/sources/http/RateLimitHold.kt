package com.theoriacodex.sources.http

import com.theoriacodex.domain.adapter.isRateLimitedSourceFailure

val Throwable.isRateLimitHold: Boolean
    get() = generateSequence(this) { it.cause }.any {
        it is HostUnavailableException && it.kind == HostOutageKind.RATE_LIMITED ||
            it.isRateLimitedSourceFailure
    }

val Throwable.rateLimitHold: HostUnavailableException?
    get() = generateSequence(this) { it.cause }.filterIsInstance<HostUnavailableException>()
        .firstOrNull { it.kind == HostOutageKind.RATE_LIMITED && it.host.isNotBlank() }

val Throwable.heldHost: String? get() = rateLimitHold?.host
