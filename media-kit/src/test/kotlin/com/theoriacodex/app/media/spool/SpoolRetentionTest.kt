package com.theoriacodex.app.media.spool

import org.junit.Assert.assertEquals
import org.junit.Test

class SpoolRetentionTest {
    @Test
    fun `eviction drops the oldest idle entries, never one with a reader, a live transfer or the current page, and counts bytes still arriving or left uncommitted (ADR 0232)`() {
        val inFlight = transferring(length = 600)
        val entries = listOf(
            SpoolUsage("read", complete(300).attach(), current = false, lastUsed = 1),
            SpoolUsage("current", complete(300), current = true, lastUsed = 2),
            SpoolUsage("arriving", inFlight, current = false, lastUsed = 3),
            SpoolUsage("old", complete(200), current = false, lastUsed = 4),
            SpoolUsage("newer", complete(200), current = false, lastUsed = 5),
            SpoolUsage("newest", complete(200), current = false, lastUsed = 6),
        )
        assertEquals(10L, inFlight.contiguousPrefix)
        assertEquals(600L, inFlight.diskBytes)

        assertEquals(listOf("old", "newer"), spoolEvictions(entries, maxBytes = 1_500, maxFiles = 10))
        assertEquals(listOf("old"), spoolEvictions(entries, maxBytes = 10_000, maxFiles = 5))
        assertEquals(listOf("old", "newer", "newest"), spoolEvictions(entries, maxBytes = 0, maxFiles = 0))
        assertEquals(emptyList<String>(), spoolEvictions(entries, maxBytes = 1_800, maxFiles = 6))

        val released = entries.map { if (it.key == "arriving") it.copy(state = inFlight.release(inFlight.claims.single().id)) else it }
        assertEquals(listOf("arriving", "old", "newer", "newest"), spoolEvictions(released, maxBytes = 0, maxFiles = 0))

        val (open, claim) = SpoolState.start(policy).attach().claimNext(1)
        val stream = checkNotNull(claim)
        val abandoned = open.head(stream.id, SpoolHead(null, null, acceptsRanges = false)).grant(stream.id, 64).first.release(stream.id)
        assertEquals(0L, abandoned.contiguousPrefix)
        assertEquals(64L, abandoned.diskBytes)
    }

    private fun complete(length: Long): SpoolState {
        val (claimed, claim) = SpoolState.start(policy).claimNext(1)
        val stream = checkNotNull(claim)
        return claimed.head(stream.id, SpoolHead(length, "\"v\"", acceptsRanges = true))
            .grant(stream.id, length.toInt()).first.commit(stream.id)
    }

    private fun transferring(length: Long): SpoolState {
        val (claimed, claim) = SpoolState.start(policy).claimNext(1)
        val stream = checkNotNull(claim)
        return claimed.head(stream.id, SpoolHead(length, "\"v\"", acceptsRanges = true)).grant(stream.id, 10).first.commit(stream.id)
    }

    private companion object {
        val policy = SpoolPolicy(maxBytes = 1_000, firstChunk = 100, maxChunk = 400)
    }
}
