package com.theoriacodex.app.media.spool

import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class SpoolHead(
    val length: Long?,
    val validator: String?,
    val acceptsRanges: Boolean,
    val multiplexed: Boolean = false,
    val origin: String? = null,
) {
    init {
        require(length == null || length >= 0)
        require(validator == null || validator.isNotBlank() && !validator.startsWith("W/"))
    }
}

internal data class SpoolPolicy(
    val maxBytes: Long = 64L * 1024 * 1024,
    val firstChunk: Long = 256L * 1024,
    val maxChunk: Long = 2L * 1024 * 1024,
    val maxRestarts: Int = 3,
    val maxFailures: Int = 3,
    val maxRangeRefusals: Int = 2,
    val backoffMs: Long = 2_000L,
    val retryBackoffMs: Long = 500L,
    val trickleMs: Long = 120_000L,
    val trickleBytes: Long = 64L * 1024,
    val progressBytes: Long = 16L * 1024,
) {
    init {
        require(firstChunk in 1..maxChunk && maxChunk <= maxBytes && maxRestarts >= 0 && maxFailures >= 0 && maxRangeRefusals >= 1 && backoffMs >= 0 && retryBackoffMs >= 0 && trickleMs > 0 && trickleBytes > 0 && progressBytes > 0)
    }
}

internal data class SpoolReadWindow(val waitedNs: Long = 0L, val bytes: Long = 0L)

internal data class SpoolSpan(val start: Long, val end: Long) {
    val size: Long get() = end - start
}

internal data class SpoolClaim(
    val id: Long,
    val start: Long,
    val end: Long?,
    val committed: Long,
    val reserved: Long,
    val awaitingHead: Boolean,
    val written: Long = 0,
) {
    val sequential: Boolean get() = end == null
    val inFlight: SpoolSpan get() = SpoolSpan(committed, reserved)
    val territory: SpoolSpan get() = SpoolSpan(committed, end ?: reserved)
}

internal sealed interface SpoolGrant {
    data class Write(val offset: Long, val bytes: Int) : SpoolGrant
    data class Skip(val bytes: Int) : SpoolGrant
    data object Stop : SpoolGrant
}

internal enum class SpoolOutcome { Complete, TooLarge, Failed }

internal data class SpoolView(val transferId: Long, val contiguousPrefix: Long, val totalLength: Long?, val outcome: SpoolOutcome?)

@ConsistentCopyVisibility
internal data class SpoolState private constructor(
    val transferId: Long,
    val head: SpoolHead?,
    val completed: List<SpoolSpan>,
    val claims: List<SpoolClaim>,
    val readers: Int,
    val rangesRefused: Boolean,
    val chunksIssued: Int,
    val restarts: Int,
    val outcome: SpoolOutcome?,
    private val extent: Long,
    private val nextClaimId: Long,
    val policy: SpoolPolicy,
    private val failures: Int = 0,
    private val sinceFailure: Long = 0,
    private val failedBefore: Long = 0,
    val failure: SpoolFailure? = null,
    private val rangeRefusals: Int = 0,
    val pausedUntil: Long? = null,
    private val newBytes: SpoolReadWindow = SpoolReadWindow(),
    private val replayedBytes: SpoolReadWindow = SpoolReadWindow(),
) {
    val contiguousPrefix: Long get() = completed.firstOrNull()?.takeIf { it.start == 0L }?.end ?: 0L

    val totalLength: Long? get() = head?.length

    val resumesWithRanges: Boolean get() = head != null && head.acceptsRanges && head.length != null &&
        head.validator != null && !rangesRefused

    val parallelRanges: Boolean get() = resumesWithRanges && head?.multiplexed == false

    val diskBytes: Long get() = maxOf(totalLength ?: 0L, extent)

    val held: Boolean get() = readers > 0 || claims.isNotEmpty()

    val view: SpoolView get() = SpoolView(transferId, contiguousPrefix, totalLength, outcome)

    fun claimNext(connections: Int): Pair<SpoolState, SpoolClaim?> {
        if (outcome != null || pausedUntil != null || claims.size >= connections) return this to null
        if (head == null) return if (claims.isEmpty()) withClaim(start = 0, end = null) else this to null
        if (!parallelRanges && claims.isNotEmpty()) return this to null
        if (rangeRefusals > 0 && claims.isNotEmpty()) return this to null
        if (!resumesWithRanges) {
            return if (head.validator != null) withClaim(start = 0, end = null) else restarted().claimNext(connections)
        }
        val range = nextRange() ?: return this to null
        return copy(chunksIssued = chunksIssued + 1).withClaim(range.start, range.end)
    }

    fun head(claimId: Long, head: SpoolHead): SpoolState {
        val claim = claim(claimId) ?: return this
        check(claim.awaitingHead) { "Each sequential answer carries one head, before any grant" }
        val known = this.head
        val answered = claims.replacing(claim.copy(awaitingHead = false))
        if (known == null) {
            if (head.length != null && head.length > policy.maxBytes) return end(SpoolOutcome.TooLarge)
            return copy(head = head, claims = answered).completedIfWhole()
        }
        if (head.validator != null && head.validator == known.validator && head.length == known.length && head.origin == known.origin) {
            return copy(claims = answered)
        }
        val restarted = restarted()
        if (restarted.outcome != null) return restarted
        return restarted.copy(claims = listOf(claim)).head(claimId, head)
    }

    fun grant(claimId: Long, bytes: Int): Pair<SpoolState, SpoolGrant> {
        require(bytes > 0)
        val claim = claim(claimId) ?: return this to SpoolGrant.Stop
        check(claim.reserved == claim.committed && !claim.awaitingHead) { "A claim answers its head and commits each grant before asking again" }
        if (claim.end != null) return grantRange(claim, claim.end, bytes)
        return grantSequential(claim, checkNotNull(head).length, bytes)
    }

    fun commit(claimId: Long, waitedNs: Long = 0L): SpoolState {
        val claim = claim(claimId) ?: return this
        if (claim.reserved == claim.committed) return this
        val done = claim.copy(committed = claim.reserved, written = claim.written + claim.inFlight.size)
        val committed = copy(
            completed = completed.including(claim.inFlight),
            claims = if (done.committed == done.end) claims - claim else claims.replacing(done),
            sinceFailure = sinceFailure + claim.inFlight.size,
            rangeRefusals = if (claim.sequential) rangeRefusals else 0,
        ).completedIfWhole()
        return if (committed.outcome != null) committed else committed.timed(waitedNs, written = claim.inFlight.size, replayed = 0)
    }

    fun endOfStream(claimId: Long, nowNanos: Long): SpoolState {
        val claim = claim(claimId) ?: return this
        check(claim.reserved == claim.committed && !claim.awaitingHead) { "A stream ends after its head and its last commit" }
        val head = head
        if (!claim.sequential || head == null || head.length != null) return attemptFailed(claimId, SpoolFailure.Transport(IOException("The media host ended the response early")), nowNanos)
        if (claim.committed < extent) return restarted()
        return copy(head = head.copy(length = claim.committed), claims = claims - claim).completedIfWhole()
    }

    fun release(claimId: Long): SpoolState = claim(claimId)?.let { copy(claims = claims - it) } ?: this

    fun waited(claimId: Long, waitedNs: Long, replayed: Int = 0): SpoolState =
        if (claim(claimId) == null) this else timed(waitedNs, written = 0L, replayed)

    fun refuseRanges(claimId: Long): SpoolState =
        if (claim(claimId) == null) this else copy(rangesRefused = true, claims = claims.filter { it.sequential })

    fun rangeRefused(claimId: Long): SpoolState = when {
        claim(claimId) == null -> this
        rangeRefusals + 1 >= policy.maxRangeRefusals -> refuseRanges(claimId)
        else -> copy(rangeRefusals = rangeRefusals + 1)
    }

    fun rangeThrottled(claimId: Long, nowNanos: Long): SpoolState {
        val refused = rangeRefused(claimId)
        if (claim(claimId) == null || refused.rangesRefused) return refused
        return refused.copy(
            pausedUntil = pausedFrom(nowNanos),
            claims = claims.filter { it.sequential || it.reserved > it.start },
        )
    }

    fun resumed(pausedUntil: Long): SpoolState = if (this.pausedUntil == pausedUntil) copy(pausedUntil = null) else this

    fun fallBack(claimId: Long): SpoolState = if (claim(claimId) == null) this else copy(rangesRefused = true).restarted()

    fun fail(claimId: Long, cause: SpoolFailure): SpoolState =
        if (claim(claimId) == null) this else end(SpoolOutcome.Failed).copy(failure = cause)

    fun attemptFailed(claimId: Long, cause: SpoolFailure, nowNanos: Long, throttled: Boolean = false): SpoolState {
        val claim = claim(claimId) ?: return this
        if (claimId < failedBefore) {
            val kept = if (claim.written >= policy.progressBytes) minOf(failures, 1) else failures
            return copy(failures = kept, pausedUntil = if (throttled) pausedFrom(nowNanos) else pausedUntil).release(claimId)
        }
        val counted = if (claim.written >= policy.progressBytes || sinceFailure >= policy.progressBytes) 0 else failures
        if (counted >= policy.maxFailures) return fail(claimId, cause)
        val paused = if (throttled) pausedFrom(nowNanos) else retryPause(cause, counted, nowNanos)
        return copy(failures = counted + 1, sinceFailure = 0, failedBefore = nextClaimId, pausedUntil = paused).release(claimId)
    }

    private fun retryPause(cause: SpoolFailure, counted: Int, nowNanos: Long): Long? =
        if (cause !is SpoolFailure.Transport || counted == 0) pausedUntil else pausedAtLeast(nowNanos, policy.retryBackoffMs shl (counted - 1))

    fun lost(cause: SpoolFailure): SpoolState = end(SpoolOutcome.Failed).copy(failure = cause)

    fun attach(): SpoolState = copy(readers = readers + 1)

    fun detach(): SpoolState {
        check(readers > 0) { "Every detach follows an attach" }
        if (readers > 1 || outcome != null) return copy(readers = readers - 1)
        return copy(readers = 0, claims = emptyList(), nextClaimId = nextClaimId + 1, failures = 0, sinceFailure = 0)
    }

    private fun restarted(): SpoolState = if (restarts >= policy.maxRestarts) end(SpoolOutcome.Failed) else SpoolState(
        transferId = transferId + 1,
        head = null,
        completed = emptyList(),
        claims = emptyList(),
        readers = readers,
        rangesRefused = rangesRefused,
        chunksIssued = 0,
        restarts = restarts + 1,
        outcome = null,
        extent = 0,
        nextClaimId = nextClaimId,
        policy = policy,
        pausedUntil = pausedUntil,
    )

    private fun timed(waitedNs: Long, written: Long, replayed: Int): SpoolState {
        val replay = replayed > 0
        val before = if (replay) replayedBytes else newBytes
        val window = SpoolReadWindow(before.waitedNs + waitedNs, before.bytes + if (replay) replayed.toLong() else written)
        if (window.waitedNs >= TimeUnit.MILLISECONDS.toNanos(policy.trickleMs)) {
            return end(SpoolOutcome.Failed).copy(failure = SpoolFailure.Trickle())
        }
        val next = if (window.bytes >= policy.trickleBytes) SpoolReadWindow() else window
        return if (replay) copy(replayedBytes = next) else copy(newBytes = next)
    }

    private fun pausedFrom(nowNanos: Long): Long = pausedAtLeast(nowNanos, policy.backoffMs)

    private fun pausedAtLeast(nowNanos: Long, ms: Long): Long {
        val until = nowNanos + TimeUnit.MILLISECONDS.toNanos(ms)
        return pausedUntil?.takeIf { it - until > 0 } ?: until
    }

    private fun completedIfWhole(): SpoolState {
        val length = totalLength
        return if (length != null && contiguousPrefix >= length) end(SpoolOutcome.Complete) else this
    }

    private fun claim(claimId: Long): SpoolClaim? = claims.firstOrNull { it.id == claimId }

    private fun end(outcome: SpoolOutcome): SpoolState = copy(outcome = outcome, claims = emptyList())

    private fun withClaim(start: Long, end: Long?): Pair<SpoolState, SpoolClaim> {
        val claim = SpoolClaim(nextClaimId, start, end, committed = start, reserved = start, awaitingHead = end == null)
        return copy(claims = claims + claim, nextClaimId = nextClaimId + 1) to claim
    }

    private fun grantRange(claim: SpoolClaim, end: Long, bytes: Int): Pair<SpoolState, SpoolGrant> {
        val granted = minOf(bytes.toLong(), end - claim.reserved)
        return reserve(claim, granted)
    }

    private fun grantSequential(claim: SpoolClaim, length: Long?, bytes: Int): Pair<SpoolState, SpoolGrant> {
        val cursor = claim.reserved
        if (length != null && cursor >= length) return release(claim.id) to SpoolGrant.Stop
        val blocking = occupied(except = claim).firstOrNull { cursor < it.end }
        if (blocking != null && blocking.start <= cursor) {
            if (parallelRanges) return release(claim.id) to SpoolGrant.Stop
            val skipped = minOf(bytes.toLong(), blocking.end - cursor)
            val moved = claim.copy(committed = cursor + skipped, reserved = cursor + skipped)
            return copy(claims = claims.replacing(moved)) to SpoolGrant.Skip(skipped.toInt())
        }
        val limit = minOf(blocking?.start ?: Long.MAX_VALUE, length ?: Long.MAX_VALUE)
        if (length == null && cursor + bytes > policy.maxBytes) return end(SpoolOutcome.TooLarge) to SpoolGrant.Stop
        return reserve(claim, minOf(bytes.toLong(), limit - cursor))
    }

    private fun reserve(claim: SpoolClaim, granted: Long): Pair<SpoolState, SpoolGrant> {
        if (granted <= 0) return release(claim.id) to SpoolGrant.Stop
        val reserved = claim.copy(reserved = claim.reserved + granted)
        val grown = copy(claims = claims.replacing(reserved), extent = maxOf(extent, reserved.reserved))
        return grown to SpoolGrant.Write(claim.reserved, granted.toInt())
    }

    private fun occupied(except: SpoolClaim? = null): List<SpoolSpan> =
        (completed + claims.filter { it != except }.map(SpoolClaim::territory))
            .filter { it.size > 0 }
            .sortedBy(SpoolSpan::start)

    private fun nextRange(): SpoolSpan? {
        val length = checkNotNull(totalLength)
        var size = policy.firstChunk
        repeat(minOf(chunksIssued, MAX_GROWTH_STEPS)) { size = if (size > policy.maxChunk / 2) policy.maxChunk else size * 2 }
        val sequential = claims.firstOrNull(SpoolClaim::sequential)
        val floor = sequential?.let { stream ->
            val ahead = occupied(except = stream).firstOrNull { it.end > stream.reserved }?.start ?: length
            minOf(stream.reserved + policy.firstChunk, maxOf(ahead, stream.reserved))
        } ?: 0L
        val gap = gaps(length)
            .map { SpoolSpan(maxOf(it.start, floor), it.end) }
            .firstOrNull { it.size > 0 && (sequential == null || it.size >= policy.firstChunk) }
            ?: return null
        return SpoolSpan(gap.start, minOf(gap.end, gap.start + size))
    }

    private fun gaps(length: Long): List<SpoolSpan> {
        val free = mutableListOf<SpoolSpan>()
        var cursor = 0L
        occupied().forEach { span ->
            if (span.start > cursor) free += SpoolSpan(cursor, span.start)
            cursor = maxOf(cursor, span.end)
        }
        if (cursor < length) free += SpoolSpan(cursor, length)
        return free
    }

    companion object {
        private const val MAX_GROWTH_STEPS = 30

        fun start(policy: SpoolPolicy = SpoolPolicy(), pausedUntil: Long? = null): SpoolState = SpoolState(
            transferId = 1,
            head = null,
            completed = emptyList(),
            claims = emptyList(),
            readers = 0,
            rangesRefused = false,
            chunksIssued = 0,
            restarts = 0,
            outcome = null,
            extent = 0,
            nextClaimId = 1,
            policy = policy,
            pausedUntil = pausedUntil,
        )

        fun complete(length: Long, policy: SpoolPolicy = SpoolPolicy()): SpoolState {
            require(length in 0..policy.maxBytes)
            return start(policy).copy(
                head = SpoolHead(length, validator = null, acceptsRanges = false),
                completed = if (length > 0) listOf(SpoolSpan(0, length)) else emptyList(),
                outcome = SpoolOutcome.Complete,
                extent = length,
            )
        }
    }
}

private fun List<SpoolClaim>.replacing(claim: SpoolClaim): List<SpoolClaim> = map { if (it.id == claim.id) claim else it }

private fun List<SpoolSpan>.including(span: SpoolSpan): List<SpoolSpan> {
    if (span.size <= 0) return this
    val merged = mutableListOf<SpoolSpan>()
    var pending = span
    sortedBy(SpoolSpan::start).forEach { existing ->
        when {
            existing.end < pending.start -> merged += existing
            existing.start > pending.end -> {
                merged += pending
                pending = existing
            }
            else -> pending = SpoolSpan(minOf(existing.start, pending.start), maxOf(existing.end, pending.end))
        }
    }
    merged += pending
    return merged.sortedBy(SpoolSpan::start)
}
