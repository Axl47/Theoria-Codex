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

        val idle = inFlight.release(inFlight.claims.single().id)
        val released = entries.map { if (it.key == "arriving") SpoolUsage("arriving", idle, current = false, lastUsed = 3) else it }
        assertEquals(listOf("arriving", "old", "newer", "newest"), spoolEvictions(released, maxBytes = 0, maxFiles = 0))

        val (open, claim) = SpoolState.start(policy).attach().claimNext(1)
        val stream = checkNotNull(claim)
        val abandoned = open.head(stream.id, SpoolHead(null, null, acceptsRanges = false)).grant(stream.id, 64).first.release(stream.id)
        assertEquals(0L, abandoned.contiguousPrefix)
        assertEquals(64L, abandoned.diskBytes)
    }

    @Test
    fun `the default budget keeps 256 small files, and 512 MiB, before it evicts (ADR 0233)`() {
        val budget = SpoolBudget()
        fun held(files: Int, bytes: Long) = List(files) { SpoolUsage(it, bytes, retained = false, lastUsed = it.toLong()) }
        fun evicted(entries: List<SpoolUsage<Int>>) = spoolEvictions(entries, budget.maxBytes, budget.maxFiles)

        assertEquals(emptyList<Int>(), evicted(held(files = 256, bytes = 2 * MIB)))
        assertEquals(listOf(0), evicted(held(files = 257, bytes = 1)))
        assertEquals(emptyList<Int>(), evicted(held(files = 8, bytes = 64 * MIB)))
        assertEquals(listOf(0), evicted(held(files = 8, bytes = 64 * MIB) + SpoolUsage(8, 1, retained = false, lastUsed = 8)))
    }

    private fun complete(length: Long): SpoolState = SpoolState.complete(length, policy)

    private fun transferring(length: Long): SpoolState {
        val (claimed, claim) = SpoolState.start(policy).claimNext(1)
        val stream = checkNotNull(claim)
        return claimed.head(stream.id, SpoolHead(length, "\"v\"", acceptsRanges = true)).grant(stream.id, 10).first.commit(stream.id)
    }

    private companion object {
        const val MIB = 1024L * 1024L
        val policy = SpoolPolicy(maxBytes = 1_000, firstChunk = 100, maxChunk = 400)
    }
}
