package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.VERSION
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, mapOf("Referer" to REFERER))

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a page promoted mid-prefetch joins the running download, which keeps its connection while growing ranges fetch ahead (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(3 * MIB)).apply { holdWholeAfter = HELD.toLong() }
        val spool = spool(host)
        val attached = CompletableDeferred<Unit>()
        val prefetch = scope.async {
            spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
                attached.complete(Unit)
                lease.awaitComplete().readBytes()
            }
        }
        attached.await()
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> lease.views.first { it.contiguousPrefix >= HELD } }
        assertTrue(host.ranges.isEmpty())

        val page = scope.async { spool.open(request, AdmissionRole.ACTIVE) { it.awaitComplete().readBytes() } }
        val first = HELD + CHUNK
        val growing = setOf("bytes=$first-${first + CHUNK - 1}", "bytes=${first + CHUNK}-${first + 3 * CHUNK - 1}", "bytes=${first + 3 * CHUNK}-${first + 7 * CHUNK - 1}")
        until { host.ranges.toSet().containsAll(growing) }
        assertEquals(1, host.wholeRequests)
        assertTrue(host.ranges.all { range -> range.removePrefix("bytes=").substringBefore('-').toInt() >= first })
        host.release()

        assertArrayEquals(host.bytes, page.await())
        assertArrayEquals(host.bytes, prefetch.await())
        assertEquals(1, host.wholeRequests)
        assertTrue(host.requests.all { it.header("Referer") == REFERER })
        assertTrue(host.requests.filter { it.header("Range") != null }.all { it.header("If-Range") == VERSION })
    }

    @Test
    fun `a range answered with another version restarts as a new transfer whose readers start over, never mixing versions (ADR 0233)`() = spoolTest {
        val old = gif(MIB, seed = 1)
        val new = gif(MIB + 10, seed = 2)
        val host = ScriptedMediaHost(old).apply { holdWholeAfter = HELD.toLong() }
        spool(host).open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            val sampled = lease.views.first { it.contiguousPrefix >= HELD }
            val read = ByteArray(READ)
            assertEquals(READ, lease.read(sampled, 0, read))
            assertArrayEquals(old.copyOf(READ), read)
            assertEquals(0, lease.read(sampled, sampled.contiguousPrefix, read))

            host.bytes = new
            host.etag = "\"v2\""
            lease.role = AdmissionRole.ACTIVE
            lease.views.first { it.transferId == sampled.transferId + 1 }
            host.release()
            assertArrayEquals(new, lease.awaitComplete().readBytes())
            assertThrows(SpoolRestartedException::class.java) { lease.read(sampled, 0, read) }
        }
        assertEquals(2, host.wholeRequests)
        assertEquals(listOf(VERSION), host.requests.mapNotNull { it.header("If-Range") }.distinct())
    }

    @Test
    fun `a host without ranges, a strong validator or a length, or one on HTTP 2, stays on one connection even for the open page (ADR 0226, 0233)`() = spoolTest {
        listOf(
            ScriptedMediaHost(gif(MIB), acceptsRanges = false),
            ScriptedMediaHost(gif(MIB), etag = null),
            ScriptedMediaHost(gif(MIB), etag = "W/\"weak\""),
            ScriptedMediaHost(gif(MIB), declaresLength = false),
            ScriptedMediaHost(gif(MIB), protocol = Protocol.HTTP_2),
        ).forEachIndexed { index, host ->
            host.holdWholeAfter = HELD.toLong()
            spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
                lease.views.first { it.contiguousPrefix >= HELD }
                host.release()
                assertArrayEquals("host $index", host.bytes, lease.awaitComplete().readBytes())
            }
            assertEquals("host $index", 1, host.requests.size)
        }
    }

    @Test
    fun `a 429 on an extra range backs off without failing the stream or marking the site rate limited (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB)).apply {
            holdWholeAfter = HELD.toLong()
            throttleRanges = true
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            until { host.throttledRanges.get() >= 1 }
            host.release()
            host.throttleRanges = false
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
        assertEquals(1, host.wholeRequests)
        assertFalse(host.outages.isSiteRateLimited(URL))
    }

    @Test
    fun `cancelling the last consumer cancels the stream and every range (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(3 * MIB)).apply {
            holdWholeAfter = HELD.toLong()
            holdRanges = true
        }
        val spool = spool(host)
        val waiting = scope.launch { spool.open(request, AdmissionRole.ACTIVE) { it.awaitComplete() } }
        until { host.ranges.size == 3 }
        waiting.cancelAndJoin()
        until { host.openBodies.get() == 0 }
        assertEquals(4, host.requests.size)
    }

    @Test
    fun `the byte cap fails a file by its declared length or its streamed bytes (ADR 0233)`() = spoolTest {
        val policy = SpoolPolicy(maxBytes = 1_000, firstChunk = 100, maxChunk = 400)
        listOf(ScriptedMediaHost(gif(2_000)), ScriptedMediaHost(gif(2_000), declaresLength = false)).forEach { host ->
            spool(host, policy).open(request, AdmissionRole.NEXT_SWIPE) { lease ->
                assertThrows(SpoolFailure.TooLarge::class.java) { runBlocking { lease.awaitComplete() } }
            }
        }
    }

    @Test
    fun `the budget evicts the oldest idle file, counts a file still arriving and never evicts the current page (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(1_000))
        val ticks = AtomicLong()
        val spool = MediaSpool(
            temporary.newFolder(), host.client, SpoolPolicy(maxBytes = 1_000, firstChunk = 100, maxChunk = 400),
            SpoolBudget(maxBytes = 2_500), clock = ticks::incrementAndGet, scope = scope, admission = MediaAdmission(),
        )
        val (current, older, newer, arriving) = listOf("a", "b", "c", "d").map { SpoolRequest("https://media.test/$it.gif", emptyMap()) }
        spool.markCurrent(listOf(current.key))
        listOf(current, older, newer).forEach { spool.open(it, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete() } }
        spool.awaitQuiescent()
        assertNull(spool.keptFile(older.key))
        assertNotNull(spool.keptFile(current.key))
        assertNotNull(spool.keptFile(newer.key))

        host.holdWholeAfter = 10
        spool.open(arriving, AdmissionRole.NEXT_SWIPE) { lease ->
            lease.views.first { it.totalLength != null }
            until { spool.keptFile(newer.key) == null }
            spool.awaitQuiescent()
            assertNotNull(spool.keptFile(current.key))
            host.release()
            lease.awaitComplete()
        }
        spool.awaitQuiescent()
        assertNull(spool.keptFile(older.key))
    }

    @Test
    fun `a stream that stops sending is cut after the stall timeout and resumes from the prefix with If-Range, over HTTP 1 and HTTP 2 (ADR 0233)`() = spoolTest {
        listOf(Protocol.HTTP_1_1, Protocol.HTTP_2).forEach { protocol ->
            val host = ScriptedMediaHost(gif(MIB), protocol = protocol).apply {
                stalls = 1
                stallAfter = HELD.toLong()
            }
            val started = System.nanoTime()
            spool(host).open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertArrayEquals("$protocol", host.bytes, lease.awaitComplete().readBytes()) }
            assertTrue("$protocol", System.nanoTime() - started >= STALL_MS * NANOS_PER_MILLI)
            assertEquals("$protocol", 1, host.wholeRequests)
            assertTrue("$protocol ${host.ranges}", host.ranges.first().startsWith("bytes=$HELD-"))
            assertTrue("$protocol", host.requests.filter { it.header("Range") != null }.all { it.header("If-Range") == VERSION })
        }
    }

    @Test
    fun `a failure says whether it was an HTTP status or anything else, and a host that keeps stalling fails after four tries (ADR 0233)`() = spoolTest {
        val missing = ScriptedMediaHost(gif(MIB)).apply { status = HTTP_NOT_FOUND }
        val http = spool(missing).open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
        assertEquals(HTTP_NOT_FOUND, (http as SpoolFailure.Http).code)
        assertEquals(1, missing.requests.size)

        val moved = ScriptedMediaHost(gif(MIB)).apply { status = HTTP_FOUND }
        val redirect = spool(moved).open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
        assertTrue("$redirect", redirect is SpoolFailure.Transport)
        assertEquals(1, moved.requests.size)

        val silent = ScriptedMediaHost(gif(MIB)).apply { stalls = Int.MAX_VALUE }
        val stalled = spool(silent).open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
        assertTrue("$stalled", stalled is SpoolFailure.Transport)
        assertEquals(MAX_TRIES, silent.requests.size)
    }

    @Test
    fun `a speculative download waits for a turn before its first request and gives it up at every chunk, while an on-screen reader never waits (ADR 0233)`() = spoolTest {
        val admission = MediaAdmission(turns = 1)
        val host = ScriptedMediaHost(gif(MIB), bytesPerSecond = 2L * MIB)
        val spool = spool(host, SpoolPolicy(firstChunk = CHUNK / 2L, maxChunk = CHUNK.toLong()), admission = admission)
        val other = admission.transfer().apply { join(AdmissionRole.NEXT_SWIPE) }
        val holding = CompletableDeferred<Long>()
        val release = CompletableDeferred<Unit>()
        val blocker = scope.launch { other.withTurn { holding.complete(0); release.await() } }
        holding.await()
        spool.open(request, AdmissionRole.DISTANT_PREFETCH) { lease ->
            delay(SETTLE_MS)
            assertTrue(host.requests.isEmpty())
            release.complete(Unit)
            blocker.join()

            lease.views.first { it.contiguousPrefix > 0 }
            val paused = CompletableDeferred<Long>()
            val resume = CompletableDeferred<Unit>()
            scope.launch { other.withTurn { paused.complete(lease.view.contiguousPrefix); resume.await() } }
            val pausedAt = paused.await()
            delay(SETTLE_MS)
            assertEquals(pausedAt, lease.view.contiguousPrefix)
            assertTrue("$pausedAt", pausedAt in CHUNK until MIB)
            resume.complete(Unit)
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }

        val visible = ScriptedMediaHost(gif(MIB))
        val held = scope.launch { other.withTurn { awaitCancellation() } }
        spool(visible, admission = admission).open(request, AdmissionRole.VISIBLE_CARD) { lease ->
            assertArrayEquals(visible.bytes, lease.awaitComplete().readBytes())
        }
        held.cancelAndJoin()
        assertEquals(1, visible.requests.size)
    }

    @Test
    fun `a speculative download asks every lease's hold before each turn, and a lease going on screen ends the wait (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB), bytesPerSecond = 2L * MIB)
        val spool = spool(host, SpoolPolicy(firstChunk = CHUNK / 2L, maxChunk = CHUNK.toLong()))
        val held = MutableStateFlow(true)
        val waits = MutableStateFlow(0)
        spool.open(request, AdmissionRole.NEXT_SWIPE, hold = { if (held.value) waits.update { it + 1 }; held.first { !it } }) { lease ->
            waits.first { it >= 1 }
            delay(SETTLE_MS)
            assertTrue(host.requests.isEmpty())
            held.value = false
            lease.views.first { it.contiguousPrefix > 0 }
            held.value = true
            val before = waits.value
            waits.first { it > before }
            val pausedAt = lease.view.contiguousPrefix
            delay(SETTLE_MS)
            assertEquals(pausedAt, lease.view.contiguousPrefix)
            assertTrue("$pausedAt", pausedAt in CHUNK until MIB)
            lease.role = AdmissionRole.VISIBLE_CARD
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a lease holds its admission consumer exactly while it is open, at its live role, and the last one to leave takes the transfer's role away (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply { holdWholeAfter = HELD.toLong() }
        val spool = spool(host)
        val entry = spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            lease.views.first { it.contiguousPrefix >= HELD }
            val transfer = lease.entry.admission
            assertEquals(AdmissionRole.NEXT_SWIPE, transfer.role)
            lease.role = AdmissionRole.DISTANT_PREFETCH
            assertEquals(AdmissionRole.DISTANT_PREFETCH, transfer.role)
            spool.open(request, AdmissionRole.ACTIVE) { assertEquals(AdmissionRole.ACTIVE, transfer.role) }
            assertEquals(AdmissionRole.DISTANT_PREFETCH, transfer.role)
            lease.entry
        }
        assertNull(entry.admission.role)
        until { host.openBodies.get() == 0 && entry.state.value.claims.isEmpty() }
    }

    @Test
    fun `a clear deletes every idle file, the current page's included, and keeps a file still arriving, which completes whole (ADR 0108)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB))
        val spool = spool(host)
        val idle = SpoolRequest("https://media.test/idle.gif", emptyMap())
        spool.open(idle, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete() }
        host.holdWholeAfter = HELD.toLong()
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            lease.views.first { it.contiguousPrefix >= HELD }
            spool.markCurrent(listOf(idle.key))
            spool.clear()
            assertNull(spool.keptFile(idle.key))
            host.release()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
        assertEquals(MIB.toLong(), spool.byteCount())
    }

    @Test
    fun `a 429 after the stream has stalled holds every new range until the backoff ends (ADR 0226, 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(2 * MIB)).apply {
            throttleRanges = true
            stalls = 1
            stallAfter = HELD.toLong()
        }
        spool(host).open(request, AdmissionRole.ACTIVE) { lease ->
            until { host.throttledRanges.get() >= 1 }
            delay(STALL_MS + SETTLE_MS * 3)
            assertTrue("${host.throttledRanges.get()}", host.throttledRanges.get() <= MAX_TRIES)
            host.throttleRanges = false
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a caller cancelled while it attaches still lets go of its lease (ADR 0233)`() = spoolTest {
        val bytes = gif(MIB)
        val host = ScriptedMediaHost(bytes)
        val holdNext = java.util.concurrent.atomic.AtomicBoolean()
        val held = ArrayDeque<Pair<kotlin.coroutines.CoroutineContext, kotlinx.coroutines.Runnable>>()
        val arrived = CompletableDeferred<Unit>()
        val gatedIo = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: kotlinx.coroutines.Runnable) {
                if (holdNext.compareAndSet(true, false)) synchronized(held) { held.addLast(context to block); arrived.complete(Unit) }
                else Dispatchers.IO.dispatch(context, block)
            }
        }
        val spool = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS, admission = MediaAdmission(), io = gatedIo)
        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val running = CompletableDeferred<Unit>()
        val caller = scope.launch {
            spool.open(request, AdmissionRole.ACTIVE, seed = { file -> copying.countDown(); finish.await(); file.writeBytes(bytes); true }) {
                running.complete(Unit)
                awaitCancellation()
            }
        }
        try {
            copying.await(); holdNext.set(true); finish.countDown()
            select { arrived.onAwait {}; running.onAwait {} }
            holdNext.set(false)
            assertEquals(1, spool.audit().entries[request.key]?.leases?.value?.size)
            caller.cancel()
        } finally {
            finish.countDown()
            synchronized(held) { ArrayList(held).also { held.clear() } }.forEach { (ctx, r) -> Dispatchers.IO.dispatch(ctx, r) }
        }
        caller.join(); spool.awaitQuiescent()
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertEquals(1, lease.entry.leases.value.size) }
    }

    @Test
    fun `a download whose file cannot be kept fails instead of leaving its readers waiting (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB))
        val folder = temporary.newFolder()
        listOf(request.key, "${request.key}.1.final").forEach { name -> File(folder, name).apply { mkdirs() }.resolve("occupied").writeText("x") }
        val spool = MediaSpool(folder, host.client, scope = scope, stallMs = STALL_MS, admission = MediaAdmission())
        val failure = spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
        assertTrue("$failure", failure is SpoolFailure.Transport)
    }

    @Test
    fun `a seed that fails midway leaves nothing behind, and one that completes is used whole (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB))
        val cut = spool(host).open(request, AdmissionRole.NEXT_SWIPE, seed = { file ->
            file.writeBytes(host.bytes.copyOf(HELD))
            throw IOException("The cached copy broke off")
        }) { lease -> lease.awaitComplete().readBytes() }
        assertArrayEquals(host.bytes, cut)
        assertEquals(1, host.requests.size)
        assertTrue("the broken copy was left on disk", temporary.root.walkTopDown().none { it.name.endsWith(".seed") })

        val whole = spool(host).open(request, AdmissionRole.NEXT_SWIPE, seed = { file -> file.writeBytes(host.bytes); true }) { lease ->
            lease.awaitComplete().readBytes()
        }
        assertArrayEquals(host.bytes, whole)
        assertEquals(1, host.requests.size)
    }

    @Test
    fun `a completed file deleted from disk or past its age is fetched again by the same spool (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB))
        val folder = temporary.newFolder()
        val now = AtomicLong(System.currentTimeMillis())
        val spool = MediaSpool(folder, host.client, clock = now::get, scope = scope, stallMs = STALL_MS, admission = MediaAdmission())
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete() }
        assertTrue(File(folder, request.key).delete())
        assertNull(spool.keptFile(request.key))
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertArrayEquals(host.bytes, lease.awaitComplete().readBytes()) }
        now.addAndGet(SpoolBudget().maxAgeMs + AGE_MARGIN_MS)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertArrayEquals(host.bytes, lease.awaitComplete().readBytes()) }
        assertEquals(3, host.wholeRequests)
    }

    @Test
    fun `a lease that leaves while its hold waits no longer holds the download back (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB))
        val spool = spool(host)
        val waiting = scope.launch { spool.open(request, AdmissionRole.NEXT_SWIPE, hold = { awaitCancellation() }) { awaitCancellation() } }
        delay(SETTLE_MS)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            delay(SETTLE_MS)
            assertTrue(host.requests.isEmpty())
            waiting.cancelAndJoin()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a download of unknown length counts against the budget as it grows (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(1_000), declaresLength = false)
        val ticks = AtomicLong()
        val spool = MediaSpool(
            temporary.newFolder(), host.client, SpoolPolicy(maxBytes = 2_000, firstChunk = 100, maxChunk = 400),
            SpoolBudget(maxBytes = 2_500), clock = ticks::incrementAndGet, scope = scope, admission = MediaAdmission(),
        )
        val (older, newer, arriving) = listOf("a", "b", "c").map { SpoolRequest("https://media.test/$it.gif", emptyMap()) }
        listOf(older, newer).forEach { spool.open(it, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete() } }
        host.bytes = gif(2_000)
        host.holdWholeAfter = 1_200
        spool.open(arriving, AdmissionRole.NEXT_SWIPE) { lease ->
            lease.views.first { it.contiguousPrefix >= 1_200 }
            until { spool.keptFile(older.key) == null }
            spool.awaitQuiescent()
            assertNotNull(spool.keptFile(newer.key))
            host.release()
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a speculative lease opened inside an admission batch is ranked in that batch, ahead of a farther step (ADR 0233, 0234)`() = spoolTest {
        val admission = MediaAdmission(turns = 1)
        val host = ScriptedMediaHost(gif(MIB))
        val spool = spool(host, admission = admission)
        val farther = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
        val requestsBeforeImage = CompletableDeferred<Int>()
        val image = CompletableDeferred<Unit>()
        val jobs = admission.batch {
            listOf(
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    farther.withTurn {
                        requestsBeforeImage.complete(host.requests.size)
                        image.await()
                    }
                },
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete() }
                },
            )
        }
        assertEquals(1, requestsBeforeImage.await())
        image.complete(Unit)
        jobs.joinAll()
    }

    @Test
    fun `a lease says whether it started the download, joined a running one or found the file complete (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply { holdWholeAfter = HELD.toLong() }
        val spool = spool(host)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { first ->
            assertEquals(SpoolOrigin.STARTED, first.origin)
            spool.open(request, AdmissionRole.ACTIVE) { second -> assertEquals(SpoolOrigin.JOINED, second.origin) }
            host.release()
            first.awaitComplete()
        }
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertEquals(SpoolOrigin.COMPLETE, lease.origin) }
    }

    @Test
    fun `a lease that joins a running download reserves no extra turn, so a reader left open after completion holds none (ADR 0233, 0234)`() = spoolTest {
        val admission = MediaAdmission(turns = 1)
        val host = ScriptedMediaHost(gif(MIB)).apply { holdWholeAfter = HELD.toLong() }
        val spool = spool(host, admission = admission)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { first ->
            first.views.first { it.contiguousPrefix >= HELD }
            spool.open(request, AdmissionRole.NEXT_SWIPE) { second ->
                host.release()
                first.awaitComplete()
                second.awaitComplete()
                val other = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
                withTimeout(SETTLE_MS * 4) { other.withTurn { } }
            }
        }
    }

    @Test
    fun `a speculative turn granted while its hold applies again gives the turn back and waits, at every grant, before it sends a request (ADR 0226, 0233)`() = spoolTest {
        val admission = MediaAdmission(turns = 1)
        val host = ScriptedMediaHost(gif(MIB))
        val spool = spool(host, admission = admission)
        val blocker = admission.transfer().apply { join(AdmissionRole.NEXT_SWIPE) }
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blocking = scope.launch { blocker.withTurn { holding.complete(Unit); release.await() } }
        holding.await()
        val held = MutableStateFlow(false)
        spool.open(request, AdmissionRole.NEXT_SWIPE, hold = { held.first { !it } }) { lease ->
            delay(SETTLE_MS)
            held.value = true
            val distant = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            val ran = scope.async { distant.withTurn { true } }
            release.complete(Unit)
            blocking.join()
            assertTrue(withTimeout(SETTLE_MS * 4) { ran.await() })
            assertTrue(host.requests.isEmpty())
            val holdingAgain = CompletableDeferred<Unit>()
            val releaseAgain = CompletableDeferred<Unit>()
            val blockingAgain = scope.launch { blocker.withTurn { holdingAgain.complete(Unit); releaseAgain.await() } }
            holdingAgain.await()
            held.value = false
            delay(SETTLE_MS)
            held.value = true
            releaseAgain.complete(Unit)
            blockingAgain.join()
            delay(SETTLE_MS)
            assertTrue(host.requests.isEmpty())
            held.value = false
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a lease following a live role applies each change and gives up its admission interest the moment its caller is cancelled (ADR 0233, 0234)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply { holdWholeAfter = HELD.toLong() }
        val spool = spool(host)
        val role = MutableStateFlow(AdmissionRole.NEXT_SWIPE)
        val opened = CompletableDeferred<SpoolLease>()
        val caller = scope.launch { spool.open(request, role) { lease -> opened.complete(lease); awaitCancellation() } }
        val transfer = opened.await().entry.admission
        role.value = AdmissionRole.DISTANT_PREFETCH
        assertEquals(AdmissionRole.DISTANT_PREFETCH, transfer.role)
        caller.cancel()
        assertNull(transfer.role)
        caller.join()
    }

    @Test
    fun `a body that is not media fails as a transport error and is not kept, so the next open fetches it again (ADR 0233)`() = spoolTest {
        val host = ScriptedMediaHost("<html>Service unavailable</html>".toByteArray())
        val spool = spool(host)
        val failure = spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
        assertTrue("$failure", failure is SpoolFailure.Transport)
        assertNull(spool.keptFile(request.key))
        host.bytes = gif(MIB)
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> assertArrayEquals(host.bytes, lease.awaitComplete().readBytes()) }
    }

    @Test
    fun `a speculative lease whose hold applies before its first turn leaves the turn to other downloads while it waits (ADR 0226, 0233, 0234)`() = spoolTest {
        val admission = MediaAdmission(turns = 1)
        val host = ScriptedMediaHost(gif(MIB))
        val spool = spool(host, admission = admission)
        val held = MutableStateFlow(true)
        spool.open(request, AdmissionRole.NEXT_SWIPE, hold = { held.first { !it } }) { lease ->
            delay(SETTLE_MS)
            val other = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            assertTrue(withTimeout(SETTLE_MS * 4) { other.withTurn { true } })
            assertTrue(host.requests.isEmpty())
            held.value = false
            assertArrayEquals(host.bytes, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a host that keeps answering without a byte the file lacks, or a URL that cannot be requested, fails as a transport error instead of retrying forever or crashing (ADR 0233)`() =
        spoolTest {
            val empty = ScriptedMediaHost(gif(MIB)).apply { truncateAt = 0 }
            val silent = spool(empty).open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
            assertTrue("$silent", silent is SpoolFailure.Transport)
            assertEquals(MAX_TRIES, empty.requests.size)

            val replaying = ScriptedMediaHost(gif(MIB), acceptsRanges = false, protocol = Protocol.HTTP_2).apply { truncateAt = HELD }
            val stuck = spool(replaying).open(request, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
            assertTrue("$stuck", stuck is SpoolFailure.Transport)
            assertEquals(MAX_TRIES + 1, replaying.requests.size)

            val host = ScriptedMediaHost(gif(MIB))
            val invalid = SpoolRequest("https://media test/animation.gif", emptyMap())
            val refused = spool(host).open(invalid, AdmissionRole.NEXT_SWIPE) { lease -> runCatching { lease.awaitComplete() }.exceptionOrNull() }
            assertTrue("$refused", refused is SpoolFailure.Transport)
            assertTrue(host.requests.isEmpty())
        }

    @Test
    fun `an opener still waiting to attach follows its live role, and once cancelled gives up its consumer and its reservation even when a joiner finds the file complete (ADR 0233, 0234)`() =
        spoolTest {
            val admission = MediaAdmission(turns = 1)
            val bytes = gif(MIB)
            val host = ScriptedMediaHost(bytes)
            val now = AtomicLong(System.currentTimeMillis())
            val spool = MediaSpool(temporary.newFolder(), host.client, clock = now::get, scope = scope, stallMs = STALL_MS, admission = admission)
            val transfer = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete().let { lease.entry.admission } }
            now.addAndGet(SpoolBudget().maxAgeMs + AGE_MARGIN_MS)
            val seeding = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val reseed = { file: File ->
                seeding.complete(Unit)
                release.await()
                file.writeBytes(bytes)
                file.setLastModified(now.get())
            }
            val blockerRole = MutableStateFlow(AdmissionRole.ACTIVE)
            val blocker = scope.launch { spool.open(request, blockerRole, seed = reseed) { } }
            val joined = CompletableDeferred<SpoolOrigin>()
            val joiner = try {
                seeding.await()
                blockerRole.value = AdmissionRole.DISTANT_PREFETCH

                val role = MutableStateFlow(AdmissionRole.NEXT_SWIPE)
                val following = scope.launch { spool.open(request, role) { } }
                until { transfer.role == AdmissionRole.NEXT_SWIPE }
                role.value = AdmissionRole.VISIBLE_CARD
                until { transfer.role == AdmissionRole.VISIBLE_CARD }
                following.cancelAndJoin()
                assertEquals(AdmissionRole.DISTANT_PREFETCH, transfer.role)

                val reserving = scope.launch { spool.open(request, AdmissionRole.NEXT_SWIPE) { } }
                until { admission.read { transfer.reservation != null } }
                val joiner = scope.launch {
                    spool.open(request, AdmissionRole.DISTANT_PREFETCH) { lease -> joined.complete(lease.origin); awaitCancellation() }
                }
                until { admission.read { transfer.consumers.size } == WAITING_OPENERS }
                val turned = CompletableDeferred<Unit>()
                val probe = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }.withTurn { turned.complete(Unit) }
                }
                delay(SETTLE_MS)
                assertTrue("the waiting opener's reservation held the only speculative turn", !turned.isCompleted)
                reserving.cancel()
                withTimeout(SETTLE_MS * 4) { probe.join() }
                assertTrue(turned.isCompleted)
                assertEquals(AdmissionRole.DISTANT_PREFETCH, transfer.role)
                assertTrue("every opener was still waiting behind the key's seed", !blocker.isCompleted && !joined.isCompleted)
                joiner
            } finally {
                release.countDown()
            }
            assertEquals(SpoolOrigin.COMPLETE, joined.await())
            joiner.cancelAndJoin()
            blocker.cancelAndJoin()
        }

    private fun spool(
        host: ScriptedMediaHost,
        policy: SpoolPolicy = SpoolPolicy(),
        stallMs: Long = STALL_MS,
        admission: MediaAdmission = MediaAdmission(),
    ) = MediaSpool(temporary.newFolder(), host.client, policy, scope = scope, stallMs = stallMs, admission = admission)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val CHUNK = 256 * 1024
        const val HELD = 100_000
        const val READ = 4_096
        const val REFERER = "https://provider.test/"
        const val TIMEOUT_MS = 20_000L
        const val POLL_MS = 5L
        const val STALL_MS = 200L
        const val SETTLE_MS = 150L
        const val WAITING_OPENERS = 3
        const val NANOS_PER_MILLI = 1_000_000L
        const val HTTP_NOT_FOUND = 404
        const val HTTP_FOUND = 302
        const val MAX_TRIES = 4
        const val AGE_MARGIN_MS = 60_000L
    }
}
