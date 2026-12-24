package com.theoriacodex.app.media.spool

import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.viewer.feedCardRetryDelayMs
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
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
                host.onRequest = { sent, _ ->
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
    fun `a range answer held without a byte never holds the transfer back once ranges are throttled or refused (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB), bytesPerSecond = PACED_BYTES_PER_S).apply {
            throttleRange = { index -> index >= 1 }
            holdRanges = true
        }
        host.onRequest = { _, index -> if (index >= 1) awaitHeldBody(host) }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            val bytes = withTimeout(REFUSAL_MS) { lease.awaitComplete().readBytes() }
            assertArrayEquals(host.bytes, bytes)
        }
        assertTrue("no range was issued: ${host.requests.map { it.header("Range") ?: "whole" }}", host.ranges.isNotEmpty())
        assertTrue("no range was throttled: ${host.ranges}", host.throttledRanges.get() > 0)
        assertEquals(1, host.heldBodies.get())
        host.release()
    }

    @Test
    fun `a 429 gives the stream back the ranges that sent nothing yet, so a live stream finishes the file on its one GET without waiting out the pause (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply {
            holdWholeAfter = 0
            throttleRanges = true
        }
        val opened = CompletableFuture<SpoolEntry>()
        host.onRequest = { _, index -> if (index >= 1) awaitStreamEnded(opened.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)) }
        val spool = MediaSpool(temporary.newFolder(), host.client, policy = SpoolPolicy(firstChunk = CHUNK, maxChunk = 2 * CHUNK), scope = scope, stallMs = STALL_MS)
        spool.open(request, AdmissionRole.ACTIVE) { lease ->
            opened.complete(lease.entry)
            until { lease.entry.state.value.pausedUntil != null }
            host.release()
            val bytes = withTimeout(LIVE_STREAM_MS) { lease.awaitComplete().readBytes() }
            assertArrayEquals(host.bytes, bytes)
        }
        assertEquals("${host.requests.map { it.header("Range") ?: "whole" }}", 1, host.wholeRequests)
    }

    @Test
    fun `a stream still alive when the pause ends finishes the file on its one GET, with no range retried ahead of it (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB), bytesPerSecond = SLOW_BYTES_PER_S).apply { throttleRanges = true }
        val opened = CompletableFuture<SpoolEntry>()
        val pausedUntil = AtomicLong(Long.MAX_VALUE)
        val resumedAt = AtomicLong(Long.MAX_VALUE)
        val arrivals = Collections.synchronizedList(mutableListOf<Long>())
        host.onRequest = { _, index ->
            if (index >= 0) {
                val arrived = System.nanoTime()
                arrivals += arrived
                if (index >= 1) awaitPaused(pausedUntil)
                if (arrived - pausedUntil.get() >= 0) awaitStreamEnded(opened.get(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            }
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            opened.complete(lease.entry)
            scope.launch {
                pausedUntil.set(checkNotNull(lease.entry.state.first { it.pausedUntil != null }.pausedUntil))
                lease.entry.state.first { it.pausedUntil == null }
                resumedAt.set(System.nanoTime())
            }
            assertArrayEquals(host.bytes, withTimeout(SLOW_STREAM_MS) { lease.awaitComplete().readBytes() })
            assertTrue("no 429 paused the transfer: ${host.ranges}", pausedUntil.get() != Long.MAX_VALUE)
            assertTrue("the pause never ended while the stream ran", resumedAt.get() != Long.MAX_VALUE && host.lastWholeByteAt - resumedAt.get() > 0)
        }
        assertEquals("${host.ranges}", 0, arrivals.count { it - pausedUntil.get() >= 0 })
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `after the pause the host sees one retried range at a time, never a burst over every connection (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(8 * MIB)).apply {
            throttleRanges = true
            stalls = 1
            stallAfter = HELD.toLong()
        }
        val pausedUntil = AtomicLong(Long.MAX_VALUE)
        val retried = AtomicInteger()
        host.onRequest = { _, index ->
            val arrived = System.nanoTime()
            if (index >= 1) awaitPaused(pausedUntil)
            if (index >= 0 && arrived - pausedUntil.get() >= 0 && retried.incrementAndGet() == 1) Thread.sleep(PROBE_HOLD_MS)
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            scope.launch { pausedUntil.set(checkNotNull(lease.entry.state.first { it.pausedUntil != null }.pausedUntil)) }
            assertArrayEquals(host.bytes, withTimeout(REFUSAL_MS) { lease.awaitComplete().readBytes() })
        }
        assertEquals("${host.ranges}", 1, retried.get())
    }

    @Test
    fun `one throttled range backs off and the transfer keeps using ranges afterwards (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB)).apply {
            stalls = 1
            stallAfter = HELD.toLong()
            throttleRange = { index -> index == 0 }
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
            assertFalse(lease.entry.state.value.rangesRefused)
        }
        assertEquals(1, host.throttledRanges.get())
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `a whole GET answered with a 5xx retries at once and one answered with a 429 retries after the backoff, and both complete once the host answers (ADR 0226, 0233)`() = spoolTest {
        for (code in listOf(HTTP_UNAVAILABLE, HTTP_TOO_MANY_REQUESTS)) {
            val bytes = gif(MIB)
            val host = ScriptedMediaHost(bytes)
            val sentAt = Collections.synchronizedList(mutableListOf<Long>())
            host.onRequest = { sent, _ ->
                if (sent.header("Range") == null) sentAt += System.nanoTime()
                host.status = code.takeIf { host.requests.size == 1 }
            }
            val completed = spool(host, SpoolPolicy(backoffMs = BACKOFF_MS)).open(request, AdmissionRole.ACTIVE) { lease ->
                lease.awaitComplete().readBytes()
            }
            assertArrayEquals("$code", bytes, completed)
            assertEquals("$code", 2, host.wholeRequests)
            if (code == HTTP_TOO_MANY_REQUESTS) assertTrue("the 429 waited out the backoff", sentAt[1] - sentAt[0] >= TimeUnit.MILLISECONDS.toNanos(BACKOFF_MS))
        }
    }

    @Test
    fun `a whole GET that keeps answering a 5xx or a 429 fails as that status after four tries, a 429 marking the site rate limited, and any other refusal fails at once (ADR 0226, 0233)`() = spoolTest {
        val tries = SpoolPolicy().maxFailures + 1
        val rows = listOf(HTTP_UNAVAILABLE to tries, HTTP_SERVER_ERROR to tries, HTTP_TOO_MANY_REQUESTS to tries, HTTP_FORBIDDEN to 1, HTTP_NOT_FOUND to 1)
        for ((code, requests) in rows) {
            val host = ScriptedMediaHost(gif(MIB)).apply { status = code }
            val failure = spool(host, SpoolPolicy(backoffMs = SHORT_BACKOFF_MS)).open(request, AdmissionRole.ACTIVE) { lease ->
                runCatching { lease.awaitComplete() }.exceptionOrNull()
            }
            assertEquals("$code", code, (failure as SpoolFailure.Http).code)
            assertEquals("$code", requests, host.requests.size)
            assertEquals("$code", code == HTTP_TOO_MANY_REQUESTS, host.outages.isSiteRateLimited(URL))
        }
    }

    @Test
    fun `a 429 that names a long wait ends the download at once, and a card waits that long (ADR 0233, 0301)`() = spoolTest {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange ->
                requests.incrementAndGet()
                exchange.responseHeaders.add("Retry-After", "300")
                exchange.sendResponseHeaders(HTTP_TOO_MANY_REQUESTS, -1)
                exchange.close()
            }
            start()
        }
        try {
            val spool = MediaSpool(temporary.newFolder(), OkHttpClient(), SpoolPolicy(backoffMs = SHORT_BACKOFF_MS), scope = scope)
            val address = "http://127.0.0.1:${server.address.port}/limited.gif"
            val failure = spool.open(SpoolRequest(address, emptyMap()), AdmissionRole.ACTIVE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
            assertEquals(300_000L, failure?.feedCardRetryDelayMs(0))
            assertEquals(1, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a 503 that names a wait is tried four times, and a card waits that long (ADR 0233, 0301)`() = spoolTest {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange ->
                requests.incrementAndGet()
                exchange.responseHeaders.add("Retry-After", "300")
                exchange.sendResponseHeaders(HTTP_UNAVAILABLE, -1)
                exchange.close()
            }
            start()
        }
        try {
            val spool = MediaSpool(temporary.newFolder(), OkHttpClient(), scope = scope, stallMs = STALL_MS)
            val address = "http://127.0.0.1:${server.address.port}/busy.gif"
            val failure = spool.open(SpoolRequest(address, emptyMap()), AdmissionRole.ACTIVE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
            assertEquals(300_000L, failure?.feedCardRetryDelayMs(0))
            assertEquals(SpoolPolicy().maxFailures + 1, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a 503 that says retry at once is seen by the spool every time, so a host that keeps answering it costs only the four tries the bound allows (ADR 0233)`() = spoolTest {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange ->
                requests.incrementAndGet()
                exchange.responseHeaders.add("Retry-After", "0")
                exchange.sendResponseHeaders(HTTP_UNAVAILABLE, -1)
                exchange.close()
            }
            start()
        }
        try {
            val spool = MediaSpool(temporary.newFolder(), OkHttpClient(), scope = scope, stallMs = STALL_MS)
            val address = "http://127.0.0.1:${server.address.port}/unavailable.gif"
            val failure = spool.open(SpoolRequest(address, emptyMap()), AdmissionRole.ACTIVE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
            assertEquals(HTTP_UNAVAILABLE, (failure as SpoolFailure.Http).code)
            assertEquals(SpoolPolicy().maxFailures + 1, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a host that ends every response after a few new bytes fails the entry after four tries, the last two after pauses of 500 ms and 1 s, and one whose every response brings the progress bound finishes (ADR 0233, 0321)`() = spoolTest {
        val sent = Collections.synchronizedList(mutableListOf<Long>())
        val dropping = ScriptedMediaHost(gif(MIB)).apply {
            truncateAt = FEW_BYTES
            onRequest = { _, _ -> sent += System.nanoTime() }
        }
        val failure = spool(dropping).open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
        assertTrue("$failure", failure is SpoolFailure.Transport)
        assertEquals(SpoolPolicy().maxFailures + 1, dropping.requests.size)
        val gaps = sent.zipWithNext { before, after -> TimeUnit.NANOSECONDS.toMillis(after - before) }
        assertTrue("$gaps", gaps[1] >= SpoolPolicy().retryBackoffMs && gaps[2] >= 2 * SpoolPolicy().retryBackoffMs)

        val honest = ScriptedMediaHost(gif(MIB)).apply { truncateAt = SpoolPolicy().progressBytes.toInt() }
        val bytes = spool(honest).open(request, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete().readBytes() }
        assertArrayEquals(honest.bytes, bytes)
        assertEquals(MIB / SpoolPolicy().progressBytes.toInt(), honest.requests.size)
    }

    private fun awaitStreamEnded(entry: SpoolEntry) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)
        while (entry.state.value.claims.any { it.sequential } && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
    }

    private fun awaitPaused(pausedUntil: AtomicLong) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)
        while (pausedUntil.get() == Long.MAX_VALUE && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
    }

    private fun awaitHeldBody(host: ScriptedMediaHost) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)
        while (host.heldBodies.get() == 0 && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
    }

    private fun spool(host: ScriptedMediaHost, policy: SpoolPolicy = SpoolPolicy()) =
        MediaSpool(temporary.newFolder(), host.client, policy, scope = scope, stallMs = STALL_MS)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val FEW_BYTES = 100
        const val HELD = 100_000
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val HTTP_SERVER_ERROR = 500
        const val HTTP_UNAVAILABLE = 503
        const val BACKOFF_MS = 1_000L
        const val SHORT_BACKOFF_MS = 20L
        const val STALL_MS = 200L
        const val REFUSAL_MS = 5_000L
        const val LIVE_STREAM_MS = 1_500L
        const val PROBE_HOLD_MS = 400L
        const val SLOW_BYTES_PER_S = 512L * 1024
        const val PACED_BYTES_PER_S = 2L * 1024 * 1024
        const val SLOW_STREAM_MS = 10_000L
        const val CHUNK = 8L
        const val MAX_REFUSED_RANGES = 5
        const val TIMEOUT_MS = 40_000L
        const val POLL_MS = 5L
    }
}
