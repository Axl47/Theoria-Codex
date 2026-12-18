package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolTrickleTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `a download that commits a few bytes between slow reads still ends, and nothing retries it (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SIZE), bytesPerSecond = SLOW)

        val failure = runCatching { spool(host).open(SpoolRequest(ScriptedMediaHost.URL, emptyMap()), AdmissionRole.ACTIVE) { it.awaitComplete() } }.exceptionOrNull()

        assertTrue("$failure", failure is SpoolFailure.Trickle)
        assertEquals(1, host.requests.size)
    }

    @Test
    fun `a host that stalls after a few bytes on every request is given up across its retries (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SIZE))
        host.stalls = Int.MAX_VALUE
        host.stallAfter = 1_000

        val failure = runCatching { spool(host).open(SpoolRequest(ScriptedMediaHost.URL, emptyMap()), AdmissionRole.ACTIVE) { it.awaitComplete() } }.exceptionOrNull()

        assertTrue("$failure", failure is SpoolFailure.Trickle)
    }

    @Test
    fun `a host that sends one byte and then waits to end the response short is given up (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SIZE))
        host.truncateAt = 1
        host.endDelayMs = STALL_MS

        val failure = runCatching { spool(host).open(SpoolRequest(ScriptedMediaHost.URL, emptyMap()), AdmissionRole.ACTIVE) { it.awaitComplete() } }.exceptionOrNull()

        assertTrue("$failure", failure is SpoolFailure.Trickle)
    }

    @Test
    fun `a slow download above the floor finishes however long it takes (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SIZE * 4), bytesPerSecond = HEALTHY)

        val bytes = spool(host).open(SpoolRequest(ScriptedMediaHost.URL, emptyMap()), AdmissionRole.ACTIVE) { it.awaitComplete().readBytes() }

        assertArrayEquals(host.bytes, bytes)
    }

    @Test
    fun `a host without ranges that replays what arrived before each new byte is still given up (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SIZE), acceptsRanges = false)
        host.stalls = Int.MAX_VALUE
        host.stallAfter = TRICKLE_BYTES + REPLAY_EXTRA
        host.onRequest = { _, _ -> host.stallAfter += 100 }

        val failure = runCatching { spool(host).open(SpoolRequest(ScriptedMediaHost.URL, emptyMap()), AdmissionRole.ACTIVE) { it.awaitComplete() } }.exceptionOrNull()

        assertTrue("$failure", failure is SpoolFailure.Trickle)
    }

    @Test
    fun `bytes that complete a window after its time was up do not restart it (ADR 0233)`() {
        val (state, claim) = downloading()
        val half = TimeUnit.MILLISECONDS.toNanos(WINDOW_MS) * 3 / 4
        val first = state.read(claim, half, TRICKLE_BYTES.toInt() - 1)
        assertNull(first.outcome)

        val second = first.read(claim, half, 1)

        assertTrue("${second.failure}", second.failure is SpoolFailure.Trickle)
    }

    @Test
    fun `the read that finishes a range still counts its time and bytes (ADR 0233)`() {
        val policy = SpoolPolicy(firstChunk = TRICKLE_BYTES, maxChunk = TRICKLE_BYTES, trickleMs = WINDOW_MS, trickleBytes = TRICKLE_BYTES)
        val (asked, sequential) = SpoolState.start(policy).claimNext(connections = 2)
        val head = SpoolHead(SIZE.toLong(), validator = "\"v\"", acceptsRanges = true)
        val (ranged, range) = asked.head(checkNotNull(sequential).id, head).claimNext(connections = 2)
        val rangeId = checkNotNull(range).id
        val most = TimeUnit.MILLISECONDS.toNanos(WINDOW_MS) * 3 / 4

        val finished = ranged.read(rangeId, most, TRICKLE_BYTES.toInt() - 1).read(rangeId, waitedNs = 1L, bytes = 1)

        assertTrue("the range is done", finished.claims.none { it.id == rangeId })
        assertNull(finished.waited(sequential.id, most).outcome)
    }

    @Test
    fun `reads twice as fast as the floor never give up over many windows, and reads at half of it always do (ADR 0233)`() {
        val random = Random(SEED)
        val floorNsPerByte = TimeUnit.MILLISECONDS.toNanos(WINDOW_MS) / TRICKLE_BYTES
        val windows = TimeUnit.MILLISECONDS.toNanos(WINDOW_MS * WINDOWS)
        repeat(ROUNDS) { round ->
            val (start, claim) = downloading()
            var fast = start
            var fastNs = 0L
            while (fastNs < windows) {
                val read = random.nextInt(1, LARGEST_READ)
                val waited = random.nextLong(read * floorNsPerByte / 4, read * floorNsPerByte / 2)
                fast = if (random.nextBoolean()) fast.read(claim, waited, read) else fast.waited(claim, waited, replayed = read)
                fastNs += waited
            }
            assertNull("round $round", fast.outcome)

            var slow = start
            var slowNs = 0L
            while (slow.outcome == null && slowNs < windows) {
                val read = random.nextInt(1, LARGEST_READ)
                slow = slow.read(claim, read * floorNsPerByte * 2, read)
                slowNs += read * floorNsPerByte * 2
            }
            assertTrue("round $round", slow.failure is SpoolFailure.Trickle)
        }
    }

    private fun downloading(): Pair<SpoolState, Long> {
        val policy = SpoolPolicy(trickleMs = WINDOW_MS, trickleBytes = TRICKLE_BYTES)
        val (asked, claim) = SpoolState.start(policy).claimNext(connections = 1)
        val id = checkNotNull(claim).id
        return asked.head(id, SpoolHead(length = null, validator = null, acceptsRanges = false)) to id
    }

    private fun SpoolState.read(claimId: Long, waitedNs: Long, bytes: Int): SpoolState =
        grant(claimId, bytes).first.commit(claimId, waitedNs)

    private fun spool(host: ScriptedMediaHost) = MediaSpool(
        temporary.newFolder(),
        host.client,
        SpoolPolicy(trickleMs = WINDOW_MS, trickleBytes = TRICKLE_BYTES),
        scope = scope,
        stallMs = STALL_MS,
        admission = MediaAdmission(),
    )

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private companion object {
        const val SIZE = 192 * 1024
        const val WINDOW_MS = 400L
        const val TRICKLE_BYTES = 64L * 1024
        const val SLOW = 48L * 1024
        const val HEALTHY = 640L * 1024
        const val STALL_MS = 200L
        const val TIMEOUT_MS = 20_000L
        const val LARGEST_READ = 8 * 1024
        const val ROUNDS = 100
        const val WINDOWS = 6L
        const val REPLAY_EXTRA = 8_000L
        const val SEED = 744
    }
}
