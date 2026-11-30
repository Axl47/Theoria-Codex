package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolRefusalTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a host that refuses every range with a 429 or a 5xx finishes on one sequential connection within one backoff, after its stream stopped at the ranges or stalled (ADR 0226, 0233)`() = spoolTest {
        for (throttles in listOf(true, false)) {
            for (stalled in listOf(false, true)) {
                val host = ScriptedMediaHost(gif(2 * MIB)).apply {
                    throttleRanges = throttles
                    failRanges = !throttles
                    holdWholeAfter = HELD.toLong()
                    if (stalled) {
                        stalls = 1
                        stallAfter = HELD.toLong()
                    }
                }
                val opened = CompletableFuture<SpoolEntry>()
                host.onRequest = { sent ->
                    if (sent.header("Range") != null) {
                        host.holdWholeAfter = Long.MAX_VALUE
                        host.release()
                        awaitStreamEnded(opened.get(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                    }
                }
                val case = "throttles=$throttles stalled=$stalled"
                spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
                    opened.complete(lease.entry)
                    val bytes = withTimeout(REFUSAL_MS) { lease.awaitComplete().readBytes() }
                    assertArrayEquals(case, host.bytes, bytes)
                }
                assertTrue("$case ${host.ranges}", host.ranges.size <= MAX_REFUSED_RANGES)
                assertEquals(case, 2, host.wholeRequests)
                assertFalse(case, host.outages.isSiteRateLimited(URL))
            }
        }
    }

    @Test
    fun `refusing ranges retires every range still claimed, so the transfer finishes while a slow range answer is still held (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB)).apply {
            throttledRangesLeft = 2
            holdRanges = true
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            val bytes = withTimeout(REFUSAL_MS) { lease.awaitComplete().readBytes() }
            assertArrayEquals(host.bytes, bytes)
            assertTrue("${host.ranges}", host.ranges.size > host.throttledRanges.get())
        }
        host.release()
    }

    @Test
    fun `one throttled range backs off and the transfer keeps using ranges afterwards (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB)).apply {
            holdWholeAfter = HELD.toLong()
            throttledRangesLeft = 1
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            until { host.throttledRanges.get() == 1 }
            host.release()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
            assertFalse(lease.entry.state.value.rangesRefused)
        }
        assertEquals(1, host.throttledRanges.get())
        assertEquals(1, host.wholeRequests)
        assertTrue("${host.ranges}", host.ranges.size > host.throttledRanges.get())
    }

    @Test
    fun `a whole GET answered with a 429 fails the entry once as that status (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply { status = HTTP_TOO_MANY_REQUESTS }
        val failure = spool(host).open(request, AdmissionRole.ACTIVE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
        assertEquals(HTTP_TOO_MANY_REQUESTS, (failure as SpoolFailure.Http).code)
        assertEquals(1, host.requests.size)
    }

    private fun awaitStreamEnded(entry: SpoolEntry) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)
        while (entry.state.value.claims.any { it.sequential } && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
    }

    private fun spool(host: ScriptedMediaHost) = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val HELD = 100_000
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val STALL_MS = 200L
        const val REFUSAL_MS = 5_000L
        const val MAX_REFUSED_RANGES = 5
        const val TIMEOUT_MS = 40_000L
        const val POLL_MS = 5L
    }
}
