package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolLookTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val first = request("first")
    private val second = request("second")
    private val third = request("third")
    private val served = gif(MIB)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a look answers only for complete content and never starts a download, with nothing cached or with one arriving (ADR 0236)`() = spoolTest {
        val host = oneRequestHost().apply { holdWholeAfter = HELD_BYTES }
        val directory = temporary.newFolder()
        val spool = spool(host, directory)

        assertNull(spool.openIfComplete(first) { it })
        assertEquals(0, host.requests.size)
        assertNull(spool.audit().entries[first.key])

        val reader = scope.async { spool.open(first, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() } }
        until { host.heldBodies.get() == 1 }
        assertNull(spool.openIfComplete(first) { it })
        assertEquals(1, spool.audit().entries.getValue(first.key).leases.value.size)
        host.release()
        reader.await()

        val (origin, bytes) = checkNotNull(spool.openIfComplete(first) { lease -> lease.origin to lease.awaitComplete().readBytes() })
        assertEquals(SpoolOrigin.COMPLETE, origin)
        assertArrayEquals(served, bytes)
        assertEquals(1, host.requests.size)
    }

    @Test
    fun `a look serves the complete file an earlier run left, never one that run discarded or left unfinished (ADR 0236, 0237)`() = spoolTest {
        val host = oneRequestHost()
        val directory = temporary.newFolder()
        File(directory, first.key).writeBytes(served)
        val discarded = File(directory, second.key).apply { writeBytes(served) }
        assertTrue(discarded.setLastModified(0L))
        File(directory, "${third.key}.1.1.part").writeBytes(served)
        val spool = spool(host, directory)

        assertArrayEquals(served, spool.openIfComplete(first) { lease -> lease.awaitComplete().readBytes() })
        assertNull(spool.openIfComplete(second) { it })
        assertNull(spool.openIfComplete(third) { it })
        assertEquals(0, host.requests.size)
    }

    @Test
    fun `a look is not a use, so the looked-at file is still the first evicted, while a real open after it moves it back (ADR 0236)`() = spoolTest {
        listOf(false, true).forEach { reopened ->
            val clock = AtomicLong(System.currentTimeMillis())
            val spool = spool(oneRequestHost(), temporary.newFolder(), SpoolBudget(maxFiles = 2), clock = clock::incrementAndGet)
            val older = spool.download(first)
            val newer = spool.download(second)
            assertTrue(checkNotNull(spool.openIfComplete(first) { true }))
            if (reopened) spool.download(first)
            spool.awaitQuiescent()
            assertTrue("both fit before the third arrives", older.isFile && newer.isFile)

            spool.download(third)
            spool.awaitQuiescent()

            assertEquals("a real open: $reopened", reopened, older.isFile)
            assertEquals("a real open: $reopened", !reopened, newer.isFile)
        }
    }

    @Test
    fun `an earlier run's files that a look serves keep the eviction order their modification times give them (ADR 0236)`() = spoolTest {
        val directory = temporary.newFolder()
        val older = leftover(directory, first, ageMs = 2 * AGE_STEP_MS)
        val newer = leftover(directory, second, ageMs = AGE_STEP_MS)
        val spool = spool(oneRequestHost(), directory, SpoolBudget(maxFiles = 2))
        assertTrue(checkNotNull(spool.openIfComplete(second) { true }))
        assertTrue(checkNotNull(spool.openIfComplete(first) { true }))
        spool.awaitQuiescent()
        assertEquals(setOf(first.key, second.key), spool.audit().entries.keys)

        spool.download(third)
        spool.awaitQuiescent()

        assertFalse(older.exists())
        assertTrue(newer.isFile)
    }

    @Test
    fun `a look that leaves while its file is being adopted does not count as a use (ADR 0236)`() = spoolTest {
        val directory = temporary.newFolder()
        val older = leftover(directory, first, ageMs = 2 * AGE_STEP_MS)
        val newer = leftover(directory, second, ageMs = AGE_STEP_MS)
        val clock = PausingClock()
        val spool = spool(oneRequestHost(), directory, SpoolBudget(maxFiles = 2), clock = clock::now)
        assertNull(spool.openIfComplete(third) { it })
        clock.arm()
        val look = scope.launch { spool.openIfComplete(first) { error("a cancelled look reached its block") } }
        clock.entered.await()
        look.cancel()
        assertEquals("PREPARE", spool.audit().ops[first.key])
        clock.resume()
        look.cancelAndJoin()
        spool.awaitQuiescent()
        assertTrue("the adopted file is kept", first.key in spool.audit().entries)

        spool.download(third)
        spool.awaitQuiescent()

        assertFalse(older.exists())
        assertTrue(newer.isFile)
    }

    @Test
    fun `an open look pins its file against retention and a clear, and lets it go when it closes (ADR 0108, 0236)`() = spoolTest {
        val spool = spool(oneRequestHost(), temporary.newFolder(), SpoolBudget(maxFiles = 1))
        val older = spool.download(first)
        val look = holdLook(spool, first)

        val newer = spool.download(second)
        spool.awaitQuiescent()
        assertTrue("the looked-at file is the least recently used, and stays", older.isFile)
        assertFalse("the budget took the other file instead", newer.exists())
        spool.clear()
        assertArrayEquals(served, older.readBytes())
        assertArrayEquals(served, ByteArray(served.size).also { look.lease.read(look.lease.view, 0, it) })

        look.close()
        spool.download(second)
        spool.awaitQuiescent()
        assertFalse(older.exists())
        assertTrue(newer.isFile)
    }

    @Test
    fun `a discard never pulls the file from under an open look, which keeps its bytes until it closes (ADR 0236, 0237)`() = spoolTest {
        val spool = spool(oneRequestHost(), temporary.newFolder())
        val file = spool.download(first)
        val look = holdLook(spool, first)

        spool.discard(look.lease.entry, look.lease.view.transferId)

        assertNull(spool.audit().entries[first.key])
        assertNull("a discarded file answers no further look", spool.openIfComplete(first) { it })
        assertArrayEquals(served, file.readBytes())
        look.close()
        spool.awaitQuiescent()
        assertFalse(file.exists())
    }

    @Test
    fun `a look that arrives while a real open prepares the key waits, answers nothing and leaves that download alone (ADR 0236)`() = spoolTest {
        val host = oneRequestHost().apply { holdWholeAfter = HELD_BYTES }
        val spool = spool(host, temporary.newFolder())
        val seeding = CompletableDeferred<Unit>()
        val seeded = CountDownLatch(1)
        val seed = { _: File ->
            seeding.complete(Unit)
            seeded.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            false
        }
        val reader = scope.async { spool.open(first, AdmissionRole.ACTIVE, seed) { lease -> lease.awaitComplete().readBytes() } }
        seeding.await()
        val look = scope.async(start = CoroutineStart.UNDISPATCHED) { spool.openIfComplete(first) { it.origin } }
        until { spool.audit().waiters[first.key] == 2 }

        seeded.countDown()

        assertNull(look.await())
        host.release()
        assertArrayEquals(served, reader.await())
        assertEquals(1, host.requests.size)
    }

    @Test
    fun `an open that queues behind a look's adoption of a file that went stale downloads with its own request, and the waiting look joins no admission transfer (ADR 0236)`() = spoolTest {
        val host = oneRequestHost()
        val directory = temporary.newFolder()
        val leftover = leftover(directory, first, ageMs = AGE_STEP_MS)
        val adopting = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.SEED && adopting.complete(Unit)) resume.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
        val spool = spool(host, directory, observer = observer)
        assertNull(spool.openIfComplete(third) { it })
        assertTrue(leftover.setLastModified(0L))
        val look = scope.async { spool.openIfComplete(request("first", LOOK)) { it.origin } }
        adopting.await()
        assertNull("a waiting look joins no admission transfer", spool.audit().roles[first.key])
        val opener = scope.async(start = CoroutineStart.UNDISPATCHED) {
            spool.open(first, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete().readBytes() }
        }
        until { spool.audit().waiters[first.key] == 2 }

        resume.countDown()

        assertNull(look.await())
        assertArrayEquals(served, opener.await())
        assertEquals(listOf(OPEN), host.requests.map { it.tag(NetworkUsage.Stack::class.java) })
    }

    @Test
    fun `a look that arrives while the key's file is being discarded answers nothing, and the open queued behind it downloads again with its own request (ADR 0236, 0237)`() = spoolTest {
        val host = oneRequestHost()
        val armed = AtomicBoolean(false)
        val fenced = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.FENCE && armed.compareAndSet(true, false)) {
                fenced.complete(Unit)
                resume.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }
        val spool = spool(host, temporary.newFolder(), observer = observer)
        spool.download(first)
        val entry = spool.audit().entries.getValue(first.key)
        armed.set(true)
        val discard = scope.launch { spool.discard(entry, entry.state.value.transferId) }
        fenced.await()
        val look = scope.async { spool.openIfComplete(request("first", LOOK)) { it.origin } }
        until { spool.audit().waiters[first.key] == 1 }
        val opener = scope.async { spool.open(first, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete().readBytes() } }
        until { spool.audit().waiters[first.key] == 2 }

        resume.countDown()

        assertNull(look.await())
        assertArrayEquals(served, opener.await())
        discard.join()
        assertEquals(listOf(OPEN, OPEN), host.requests.map { it.tag(NetworkUsage.Stack::class.java) })
    }

    @Test
    fun `a look during a download that restarts answers nothing and leaves the restart to finish, after which it answers the new bytes (ADR 0236, 0237)`() = spoolTest {
        val next = gif(MIB + 10, seed = 2)
        val host = ScriptedMediaHost(served).apply { holdWholeAfter = HELD_BYTES }
        val spool = spool(host, temporary.newFolder())

        spool.open(first, AdmissionRole.NEXT_SWIPE) { lease ->
            val earlier = lease.views.first { it.contiguousPrefix >= HELD_BYTES }.transferId
            host.bytes = next
            host.etag = "\"v2\""
            lease.role = AdmissionRole.ACTIVE
            lease.views.first { it.transferId > earlier }

            assertNull(spool.openIfComplete(first) { it })
            assertEquals(1, spool.audit().entries.getValue(first.key).leases.value.size)

            host.release()
            lease.awaitComplete()
        }

        assertArrayEquals(next, spool.openIfComplete(first) { lease -> lease.awaitComplete().readBytes() })
    }

    @Test
    fun `two looks and an open waiting on one adoption share the file without a request, and only the open counts as a use (ADR 0236)`() = spoolTest {
        listOf(false, true).forEach { opened ->
            val host = oneRequestHost()
            val directory = temporary.newFolder()
            val older = leftover(directory, first, ageMs = 2 * AGE_STEP_MS)
            val newer = leftover(directory, second, ageMs = AGE_STEP_MS)
            val clock = PausingClock()
            val spool = spool(host, directory, SpoolBudget(maxFiles = 2), clock = clock::now)
            assertTrue(checkNotNull(spool.openIfComplete(second) { true }))
            clock.arm()
            val looks = mutableListOf(scope.async { spool.openIfComplete(first) { it.entry to it.awaitComplete().readBytes() } })
            clock.entered.await()
            looks += scope.async { spool.openIfComplete(first) { it.entry to it.awaitComplete().readBytes() } }
            until { spool.audit().waiters[first.key] == 2 }
            val opener = if (!opened) null else scope.async { spool.open(first, AdmissionRole.ACTIVE) { lease -> lease.origin } }
            if (opened) until { spool.audit().waiters[first.key] == 3 }

            clock.resume()

            val answers = looks.map { checkNotNull(it.await()) }
            assertSame(answers[0].first, answers[1].first)
            answers.forEach { assertArrayEquals(served, it.second) }
            if (opener != null) assertEquals(SpoolOrigin.COMPLETE, opener.await())
            assertEquals(0, host.requests.size)

            spool.download(third)
            spool.awaitQuiescent()

            assertEquals("opened: $opened", opened, older.isFile)
            assertEquals("opened: $opened", !opened, newer.isFile)
        }
    }

    @Test
    fun `a look never answers for a file this run already dropped but could not delete (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        val leftover = leftover(directory, first, ageMs = AGE_STEP_MS)
        val spool = spool(oneRequestHost(), directory)

        readOnly(directory) {
            spool.clear()
            spool.awaitQuiescent()

            assertTrue("the clear could not delete it", leftover.isFile)
            assertNull(spool.openIfComplete(first) { it })
        }
    }

    @Test
    fun `a look leaves a failed download that a reader still holds as the key's entry (ADR 0236)`() = spoolTest {
        val host = oneRequestHost().apply { status = NOT_FOUND }
        val spool = spool(host, temporary.newFolder())

        spool.open(first, AdmissionRole.ACTIVE) { lease ->
            lease.views.first { it.outcome == SpoolOutcome.Failed }

            assertNull(spool.openIfComplete(first) { it })

            assertSame(lease.entry, spool.audit().entries[first.key])
            assertEquals(emptyMap<String, String>(), spool.audit().ops)
        }
        assertEquals(1, host.requests.size)
    }

    private class HeldLook(val lease: SpoolLease, private val release: CompletableDeferred<Unit>, private val job: kotlinx.coroutines.Job) {
        suspend fun close() {
            release.complete(Unit)
            job.join()
        }
    }

    private suspend fun holdLook(spool: MediaSpool, request: SpoolRequest): HeldLook {
        val leased = CompletableDeferred<SpoolLease>()
        val release = CompletableDeferred<Unit>()
        val job = scope.launch {
            spool.openIfComplete(request) { lease ->
                leased.complete(lease)
                release.await()
            }
        }
        return HeldLook(leased.await(), release, job)
    }

    private class PausingClock {
        val entered = CompletableDeferred<Unit>()
        private val armed = AtomicBoolean(false)
        private val resumed = CountDownLatch(1)

        fun arm() = armed.set(true)

        fun resume() = resumed.countDown()

        fun now(): Long {
            if (armed.compareAndSet(true, false)) {
                entered.complete(Unit)
                resumed.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            return System.currentTimeMillis()
        }
    }

    private fun oneRequestHost() = ScriptedMediaHost(served, acceptsRanges = false)

    private suspend fun MediaSpool.download(request: SpoolRequest): File =
        open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }

    private fun leftover(directory: File, request: SpoolRequest, ageMs: Long): File = File(directory, request.key).apply {
        writeBytes(served)
        check(setLastModified(System.currentTimeMillis() - ageMs))
    }

    private fun request(name: String, usage: NetworkUsage.Stack = OPEN) = SpoolRequest("$URL?$name", mapOf(), usage)

    private fun spool(
        host: ScriptedMediaHost,
        directory: File,
        budget: SpoolBudget = SpoolBudget(),
        observer: SpoolLockObserver = SpoolLockObserver.None,
        clock: () -> Long = System::currentTimeMillis,
    ) = MediaSpool(directory, host.client, budget = budget, clock = clock, scope = scope, admission = MediaAdmission(), observer = observer)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val NOT_FOUND = 404
        const val HELD_BYTES = 64L * 1024
        const val AGE_STEP_MS = 60_000L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        val OPEN = NetworkUsage.Stack.DOWNLOAD
        val LOOK = NetworkUsage.Stack.IMAGE
    }
}
