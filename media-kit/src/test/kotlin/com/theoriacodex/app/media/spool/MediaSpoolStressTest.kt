package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Protocol
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolStressTest {
    @get:Rule val temporary = TemporaryFolder()
    private val request = SpoolRequest(URL, emptyMap())

    @Test
    fun `random opens and reopens, role changes, holds, cancellations, stuck lookups, version changes, stalls and 429s leave no stranded claim, reservation, response or part file, and the next open completes (ADR 0233, 0234, 0307)`() {
        repeat(RUNS) { run ->
            val seed = FIRST_SEED + run
            try {
                runBlocking(Dispatchers.IO) { withTimeout(RUN_TIMEOUT_MS) { stress(seed) } }
            } catch (failure: Throwable) {
                throw AssertionError("seed $seed", failure)
            }
        }
    }

    private suspend fun stress(seed: Int) = coroutineScope {
        val random = Random(seed)
        val size = MIB + random.nextInt(2 * MIB)
        val versions = CopyOnWriteArrayList(listOf(gif(size, seed)))
        val protocol = if (random.nextBoolean()) Protocol.HTTP_2 else Protocol.HTTP_1_1
        val host = ScriptedMediaHost(versions.first(), protocol = protocol, bytesPerSecond = BYTES_PER_SECOND)
        val lookups = Random(seed.inv())
        host.ignoresCancel = random.nextBoolean()
        host.onRequest = { _, _ -> Thread.sleep(synchronized(lookups) { if (lookups.nextInt(STUCK_ODDS) == 0) lookups.nextLong(STUCK_MS) else 0L }) }
        val directory = temporary.newFolder()
        val admission = MediaAdmission(turns = 1)
        val transfers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val held = MutableStateFlow(false)
        try {
            val spool = MediaSpool(directory, host.client, SpoolPolicy(firstChunk = CHUNK / 2L, maxChunk = CHUNK.toLong()), scope = transfers, stallMs = STALL_MS, admission = admission)
            val openers = List(OPENERS) {
                val own = Random(random.nextInt())
                launch { repeat(OPENS) { open(spool, own, held, versions) } }
            }
            repeat(CHAOS_STEPS) {
                delay(random.nextLong(CHAOS_MIN_MS, CHAOS_MAX_MS))
                when (random.nextInt(CHAOS_KINDS)) {
                    0 -> host.throttleRanges = !host.throttleRanges
                    1 -> {
                        versions += gif(size, seed + versions.size)
                        host.publish(versions.last(), "\"v${versions.size}\"")
                    }
                    2 -> {
                        host.stallAfter = random.nextLong(size.toLong())
                        host.stalls = 1
                    }
                    3 -> held.value = !held.value
                    else -> openers.random(random).cancel()
                }
            }
            host.throttleRanges = false
            host.stalls = 0
            held.value = false
            openers.forEach { it.cancelAndJoin() }
            assertIdle(host, transfers, directory, admission)
            val bytes = spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete().readBytes() }
            assertTrue(versions.any { it.contentEquals(bytes) })
            assertIdle(host, transfers, directory, admission)
        } finally {
            transfers.cancel()
        }
    }

    private suspend fun open(spool: MediaSpool, random: Random, held: MutableStateFlow<Boolean>, versions: List<ByteArray>) {
        delay(random.nextLong(OPEN_DELAY_MS))
        val role = MutableStateFlow(AdmissionRole.entries.random(random))
        val hold: suspend () -> Unit = if (random.nextInt(HOLD_ODDS) == 0) ({ held.first { !it } }) else ({})
        val changes = List(random.nextInt(MAX_ROLE_CHANGES)) { random.nextLong(ROLE_CHANGE_MS) to AdmissionRole.entries.random(random) }
        spool.open(request, role, hold = hold) { lease ->
            for ((pause, next) in changes) {
                delay(pause)
                role.value = next
            }
            val file = withTimeoutOrNull(OPENER_WAIT_MS) { runCatching { lease.awaitComplete() }.getOrNull() }
            file?.readBytes()?.let { bytes -> assertTrue(versions.any { it.contentEquals(bytes) }) }
        }
    }

    private suspend fun assertIdle(host: ScriptedMediaHost, transfers: CoroutineScope, directory: File, admission: MediaAdmission) {
        withTimeout(IDLE_MS) {
            while (true) {
                val running = transfers.coroutineContext.job.children.toList()
                if (running.isEmpty()) break
                running.joinAll()
            }
        }
        withTimeout(IDLE_MS) { while (host.openBodies.get() > 0) delay(POLL_MS) }
        val parts = directory.listFiles().orEmpty().filter { it.name.endsWith(PART_SUFFIX) }
        assertTrue("$parts", parts.size <= 1)
        val other = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
        withTimeout(IDLE_MS) { other.withTurn { } }
    }

    private companion object {
        const val RUNS = 12
        const val FIRST_SEED = 7_000
        const val MIB = 1024 * 1024
        const val CHUNK = 256 * 1024
        const val BYTES_PER_SECOND = 16L * MIB
        const val OPENERS = 6
        const val OPENS = 3
        const val STUCK_ODDS = 4
        const val STUCK_MS = 60L
        const val CHAOS_STEPS = 16
        const val CHAOS_KINDS = 5
        const val CHAOS_MIN_MS = 5L
        const val CHAOS_MAX_MS = 40L
        const val OPEN_DELAY_MS = 120L
        const val HOLD_ODDS = 3
        const val MAX_ROLE_CHANGES = 4
        const val ROLE_CHANGE_MS = 40L
        const val OPENER_WAIT_MS = 600L
        const val STALL_MS = 150L
        const val IDLE_MS = 3_000L
        const val POLL_MS = 5L
        const val RUN_TIMEOUT_MS = 20_000L
        const val PART_SUFFIX = ".part"
    }
}
