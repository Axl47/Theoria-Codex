package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Redirect
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolOriginTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val first = gif(2 * MIB, seed = 1)
    private val second = gif(2 * MIB, seed = 2)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `ranges redirected to another file with the same length and ETag are not written, so the stream finishes the first file alone (ADR 0233)`() = spoolTest {
        assertRangesRefusedWhenRedirectedTo(SECOND_URL)
    }

    @Test
    fun `ranges redirected to the same path with another query are another file, so they are not written either (ADR 0233)`() = spoolTest {
        assertRangesRefusedWhenRedirectedTo(OTHER_QUERY_URL)
    }

    @Test
    fun `a resumed GET redirected to another file with the same length and ETag starts a new transfer instead of continuing the first file (ADR 0232, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(first, acceptsRanges = false).apply {
            stalls = 1
            stallAfter = HELD.toLong()
        }
        val wholes = AtomicInteger()
        host.redirect = { _, _ -> if (wholes.getAndIncrement() == 0) Redirect(FIRST_URL, first) else Redirect(SECOND_URL, second) }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            assertArrayEquals(second, lease.awaitComplete().readBytes())
            assertTrue(lease.entry.state.value.transferId > INITIAL_TRANSFER)
        }
        assertEquals("the first GET never stalled", 0, host.stalls)
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `a date less than a minute older than the answer's Date validates nothing, so it gets no ranges, while an older one does (ADR 0233)`() = spoolTest {
        for ((served, ranged) in listOf(SECONDS_LATER to false, MINUTE_LATER to true)) {
            val host = ScriptedMediaHost(first, etag = null, bytesPerSecond = PACED_BYTES_PER_S).apply {
                lastModified = MODIFIED
                date = served
            }
            spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
                assertArrayEquals(first, lease.awaitComplete().readBytes())
                if (!ranged) assertNull(lease.entry.state.value.head?.validator)
            }
            assertEquals("Date $served: ${host.ranges}", ranged, host.ranges.isNotEmpty())
        }
    }

    private suspend fun assertRangesRefusedWhenRedirectedTo(rangeUrl: String) {
        val host = ScriptedMediaHost(first).apply { holdWholeAfter = HELD.toLong() }
        host.redirect = { _, index -> if (index >= 0) Redirect(rangeUrl, second) else Redirect(FIRST_URL, first) }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            withTimeoutOrNull(REFUSAL_WAIT_MS) { lease.entry.state.first { it.rangesRefused } }
            host.holdWholeAfter = Long.MAX_VALUE
            host.release()
            assertArrayEquals(first, lease.awaitComplete().readBytes())
            assertTrue(lease.entry.state.value.rangesRefused)
            assertEquals(INITIAL_TRANSFER, lease.entry.state.value.transferId)
        }
        assertTrue("no range was issued", host.ranges.isNotEmpty())
        assertEquals("the first stream did not finish the file", 1, host.wholeRequests)
    }

    private fun spool(host: ScriptedMediaHost) = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private companion object {
        const val MIB = 1024 * 1024
        const val HELD = 100_000
        const val STALL_MS = 200L
        const val TIMEOUT_MS = 30_000L
        const val REFUSAL_WAIT_MS = 5_000L
        const val INITIAL_TRANSFER = 1L
        const val PACED_BYTES_PER_S = 2L * 1024 * 1024
        const val FIRST_URL = "https://cdn.media.test/download?id=1"
        const val SECOND_URL = "https://cdn.media.test/b.gif"
        const val OTHER_QUERY_URL = "https://cdn.media.test/download?id=2"
        const val MODIFIED = "Mon, 30 Nov 2026 00:00:00 GMT"
        const val SECONDS_LATER = "Mon, 30 Nov 2026 00:00:30 GMT"
        const val MINUTE_LATER = "Mon, 30 Nov 2026 00:01:00 GMT"
    }
}
