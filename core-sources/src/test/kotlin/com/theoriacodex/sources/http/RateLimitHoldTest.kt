package com.theoriacodex.sources.http

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class RateLimitHoldTest {
    @Test
    fun `a rate limit reads as one whether it is the tracker's refusal, an adapter's failure or either wrapped in another exception (ADR 0050)`() {
        val refusal = HostUnavailableException("booru.example", HostOutageKind.RATE_LIMITED)
        val adapter = SourceAdapterException(SourceFailureReason.RATE_LIMITED, "limited")
        val holds = listOf(refusal, adapter, IOException("wrapped", refusal), IllegalStateException(RuntimeException(adapter)))
        val others = listOf(
            HostUnavailableException("booru.example", HostOutageKind.CHALLENGE),
            SourceAdapterException(SourceFailureReason.NETWORK, "offline"),
            IOException("plain"),
        )

        assertEquals(holds.map { true } + others.map { false }, (holds + others).map { it.isRateLimitHold })
    }
}
