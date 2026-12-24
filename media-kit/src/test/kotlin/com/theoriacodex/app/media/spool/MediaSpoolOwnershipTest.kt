package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolOwnershipTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a claim issued just as its driver is cancelled is still released, so the next open of the key completes (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply {
            stalls = 1
            stallAfter = HELD.toLong()
            holdRanges = true
        }
        val spool = spool(host)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            val entry = lease.entry
            val cut = scope.launch(Dispatchers.Unconfined) {
                entry.state.first { state -> state.claims.any { it.id == SECOND_CLAIM } }
                entry.transfer?.cancel()
            }
            cut.join()
            until { entry.state.value.claims.isEmpty() }
            host.release()
        }
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertArrayEquals(host.bytes, lease.awaitComplete().readBytes()) }
    }

    @Test
    fun `a write granted just before its version fell back is refused, so no part of the old version is left behind (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply { holdWholeAfter = HELD.toLong() }
        val spool = spool(host)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            val entry = lease.entry
            val first = entry.state.value.transferId
            val fall = scope.launch(Dispatchers.Unconfined) {
                val granted = entry.state.first { state -> state.claims.any { it.reserved > it.committed } }
                entry.update { it.fallBack(granted.claims.first { claim -> claim.reserved > claim.committed }.id) }
            }
            host.release()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
            fall.join()
            assertTrue(entry.state.value.transferId != first)
            assertFalse(entry.part(first).exists())
        }
    }

    @Test
    fun `a transfer that fails leaves no reserved or running turn behind while its reader stays open (ADR 0233, 0234)`() = spoolTest {
        val admission = MediaAdmission(turns = 1)
        val host = ScriptedMediaHost(gif(MIB)).apply { status = HTTP_NOT_FOUND }
        val spool = spool(host, admission)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            val failure = runCatching { lease.awaitComplete() }.exceptionOrNull()
            assertTrue("$failure", failure is SpoolFailure.Http)
            val other = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            withTimeout(SETTLE_MS) { other.withTurn { } }
        }
    }

    @Test
    fun `a worker that outlives its dropped entry cannot publish over the entry that replaced it (ADR 0233)`() = spoolTest {
        val stale = gif(SMALL, seed = 1)
        val current = gif(SMALL, seed = 2)
        val host = ScriptedMediaHost(stale, etag = null).apply {
            holdWholeAfter = 0
            ignoresCancel = true
        }
        val spool = spool(host)
        spool.open(request, AdmissionRole.ACTIVE) { until { host.requests.size == 1 } }
        host.holdWholeAfter = Long.MAX_VALUE
        host.bytes = current
        spool.open(request, AdmissionRole.ACTIVE) { lease -> assertArrayEquals(current, lease.awaitComplete().readBytes()) }
        host.release()
        until { host.openBodies.get() == 0 }
        delay(SETTLE_MS)
        assertArrayEquals(current, spool.keptFile(request.key)?.readBytes())
    }

    @Test
    fun `a resumable entry whose driver ignores cancellation is resumed beside it, so reopening it completes while the old body is still blocked (ADR 0233, 0308)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB), protocol = Protocol.HTTP_2).apply {
            holdWholeAfter = HELD.toLong()
            ignoresCancel = true
        }
        val spool = spool(host)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { until { host.heldBodies.get() > 0 } }
        host.holdWholeAfter = Long.MAX_VALUE
        withTimeout(REOPEN_MS) {
            spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertArrayEquals(host.bytes, lease.awaitComplete().readBytes()) }
        }
        assertEquals("the first driver's body was still blocked", 1, host.heldBodies.get())
        host.release()
        until { host.openBodies.get() == 0 }
        delay(SETTLE_MS)
        assertArrayEquals(host.bytes, spool.keptFile(request.key)?.readBytes())
    }

    @Test
    fun `a detach never waits for a driver that ignores cancellation, another key attaches, and the abandoned writer adds nothing to the kept partial (ADR 0233, 0308)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB), acceptsRanges = false).apply {
            holdWholeAfter = HELD.toLong()
            ignoresCancel = true
        }
        val spool = MediaSpool(temporary.newFolder(), host.client, scope = scope)
        val abandoned = CompletableDeferred<Pair<SpoolEntry, Long>>()
        val other = scope.async {
            val (entry, left) = abandoned.await()
            entry.state.first { it.readers == 0 }
            spool.open(SpoolRequest("$URL?other", emptyMap()), AdmissionRole.ACTIVE) { lease ->
                (System.nanoTime() - left).also { lease.awaitComplete() }
            }
        }
        val driver = spool.open(request, AdmissionRole.ACTIVE) { lease ->
            until { host.heldBodies.get() > 0 }
            host.holdWholeAfter = Long.MAX_VALUE
            checkNotNull(lease.entry.transfer).also { abandoned.complete(lease.entry to System.nanoTime()) }
        }
        val detachMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - abandoned.await().second)
        assertTrue("the abandoned detach took $detachMs ms after the first lease left", detachMs < DRAIN_BOUND_MS)
        val attachMs = TimeUnit.NANOSECONDS.toMillis(other.await())
        assertTrue("the other key's attach came $attachMs ms after the first lease left", attachMs < DRAIN_BOUND_MS)
        assertEquals(1, host.heldBodies.get())
        val entry = abandoned.await().first
        host.release()
        driver.join()
        assertEquals(HELD.toLong(), entry.part(entry.state.value.transferId).length())
        assertEquals(null, spool.keptFile(request.key))
    }

    @Test
    fun `publishing a version deletes the parts its earlier versions left, whoever observes the change (ADR 0233)`() {
        val directory = temporary.newFolder()
        val bytes = gif(SMALL)
        val complete = SpoolState.complete(bytes.size.toLong())
        val entry = SpoolEntry(request.key, request, directory, complete, MediaAdmission().transfer(), generation = 1, maxConnections = 1)
        entry.part(complete.transferId - 1).writeBytes(gif(MIB))
        entry.part(complete.transferId).writeBytes(bytes)
        entry.finish(complete)
        assertArrayEquals(bytes, entry.final.readBytes())
        assertEquals(listOf(entry.final.name), directory.list().orEmpty().toList())
    }

    @Test
    fun `an idle entry kept for resume holds only its current version's part, whoever saw the version change (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply { holdWholeAfter = HELD.toLong() }
        val entry = spool(host).open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            until { lease.view.contiguousPrefix > 0 }
            lease.entry.also { it.part(it.state.value.transferId - 1).writeBytes(gif(SMALL)) }
        }
        val current = entry.part(entry.state.value.transferId)
        assertEquals(listOf(current.name), current.parentFile?.list().orEmpty().toList())
    }

    @Test
    fun `a 429 pause outlives a swipe away and back, so reopening the entry sends nothing until it ends (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB)).apply {
            holdWholeAfter = HELD.toLong()
            throttleRanges = true
        }
        val spool = spool(host)
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.entry.state.first { it.pausedUntil != null } }
        delay(SETTLE_MS)
        val sent = host.requests.size
        spool.open(request, AdmissionRole.ACTIVE) { lease ->
            delay(QUIET_MS)
            assertEquals(sent, host.requests.size)
            host.throttleRanges = false
            host.release()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a 429 on the first answer keeps its pause after the last reader leaves and the entry is dropped, so a reopen sends nothing until it ends (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL)).apply { status = HTTP_TOO_MANY_REQUESTS }
        val spool = spool(host)
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.entry.state.first { it.pausedUntil != null } }
        val sent = host.requests.size
        host.status = null
        spool.open(request, AdmissionRole.ACTIVE) { lease ->
            assertEquals("the reopen is a new entry", SpoolOrigin.STARTED, lease.origin)
            delay(QUIET_MS)
            assertEquals("the reopen sent a request during the pause", sent, host.requests.size)
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a new version's claim issued before the driver sees the restart keeps its request, so the restart costs one whole request (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply { holdWholeAfter = HELD.toLong() }
        spool(host).open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            val entry = lease.entry
            until { host.heldBodies.get() > 0 }
            host.holdWholeAfter = Long.MAX_VALUE
            val restart = scope.launch(Dispatchers.Unconfined) {
                val ranged = entry.state.first { state -> state.claims.any { !it.sequential } }
                entry.update { it.fallBack(ranged.claims.first { claim -> !claim.sequential }.id) }
            }
            lease.role = AdmissionRole.ACTIVE
            restart.join()
            host.release()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `two version changes between driver steps keep the newer version's part, so the transfer completes (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply {
            holdWholeAfter = HELD.toLong()
            ignoresCancel = true
        }
        spool(host).open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            val entry = lease.entry
            until { host.heldBodies.get() > 0 }
            host.holdWholeAfter = Long.MAX_VALUE
            val restarts = scope.launch(Dispatchers.Unconfined) {
                val ranged = entry.state.first { state -> state.claims.any { !it.sequential } }
                entry.update { it.fallBack(ranged.claims.first { claim -> !claim.sequential }.id) }
                val streaming = entry.state.first { state -> state.transferId == ranged.transferId + 1 && state.claims.isNotEmpty() }
                entry.update { it.fallBack(streaming.claims.first().id) }
            }
            lease.role = AdmissionRole.ACTIVE
            restarts.join()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
            assertTrue(entry.state.value.transferId >= INITIAL_TRANSFER + 2)
        }
        host.release()
    }

    @Test
    fun `a range answered with a newer date by an edge that ignores If-Range restarts as a new transfer, never mixing versions (ADR 0233)`() = spoolTest {
        val replacement = gif(2 * MIB, seed = 2)
        val host = ScriptedMediaHost(gif(2 * MIB, seed = 1), etag = null).apply {
            lastModified = OLD_DATE
            date = SERVED_AT
            ignoresIfRange = true
            holdWholeAfter = HELD.toLong()
        }
        host.onRequest = { sent, _ ->
            if (sent.header("Range") != null) {
                synchronized(host) {
                    host.holdWholeAfter = Long.MAX_VALUE
                    host.bytes = replacement
                    host.lastModified = NEW_DATE
                }
                host.release()
            }
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            assertArrayEquals(replacement, lease.awaitComplete().readBytes())
            assertTrue(lease.entry.state.value.transferId > INITIAL_TRANSFER)
        }
        assertTrue(host.ranges.isNotEmpty())
        assertTrue(host.requests.filter { it.header("Range") != null }.all { it.header("If-Range") == OLD_DATE })
    }

    private fun spool(host: ScriptedMediaHost, admission: MediaAdmission = MediaAdmission()) =
        MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS, admission = admission)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val SMALL = 4_000
        const val HELD = 100_000
        const val SECOND_CLAIM = 2L
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val STALL_MS = 200L
        const val SETTLE_MS = 600L
        const val TIMEOUT_MS = 20_000L
        const val REOPEN_MS = 5_000L
        const val DRAIN_BOUND_MS = 1_500L
        const val QUIET_MS = 500L
        const val INITIAL_TRANSFER = 1L
        const val POLL_MS = 5L
        const val OLD_DATE = "Mon, 30 Nov 2026 00:00:00 GMT"
        const val NEW_DATE = "Mon, 30 Nov 2026 00:00:01 GMT"
        const val SERVED_AT = "Mon, 30 Nov 2026 00:05:00 GMT"
    }
}
