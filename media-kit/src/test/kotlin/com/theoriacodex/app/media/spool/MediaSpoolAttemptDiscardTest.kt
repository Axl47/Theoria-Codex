package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolAttemptDiscardTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val first = gif(MIB, seed = 1)
    private val second = gif(MIB + 10, seed = 2)
    private val host = ScriptedMediaHost(first).apply { holdWholeAfter = HELD_BYTES }

    @After
    fun tearDown() {
        host.release()
        scope.cancel()
    }

    @Test
    fun `a discard naming the attempt a reader read changes nothing once the download restarted, so the new attempt and its readers finish (ADR 0237)`() =
        spoolTest {
            val spool = spool(temporary.newFolder())
            val other = scope.async(start = CoroutineStart.UNDISPATCHED) {
                spool.open(request, AdmissionRole.NEXT_SWIPE) { lease -> lease.awaitComplete().readBytes() }
            }
            spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
                val read = lease.views.first { it.contiguousPrefix >= HELD_BYTES }
                changeVersion()
                lease.role = AdmissionRole.ACTIVE
                val restarted = lease.views.first { it.transferId > read.transferId }.transferId

                lease.discard(read)

                assertEquals(restarted, lease.view.transferId)
                assertNotEquals(SpoolOutcome.Failed, lease.view.outcome)
                assertSame(lease.entry, spool.audit().entries[request.key])
                assertEquals(0, spool.audit().doomed)
                host.release()
                assertArrayEquals(second, lease.awaitComplete().readBytes())
            }
            assertArrayEquals("the other reader of the new attempt finished", second, other.await())
            spool.awaitQuiescent()
            assertArrayEquals(second, requireNotNull(spool.audit().entries[request.key]?.finalFile?.value).readBytes())
        }

    @Test
    fun `a restart answer that arrives after a discard was accepted starts no new attempt (ADR 0237)`() = spoolTest {
        val answer = CountDownLatch(1)
        val asked = CountDownLatch(1)
        host.onRequest = { _, range ->
            if (range >= 0) {
                asked.countDown()
                answer.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }
        val armed = AtomicBoolean(false)
        val answeredAtFence = AtomicInteger()
        val spool = spool(temporary.newFolder()) { site, _, _ ->
            if (site == SpoolLockSite.FENCE && armed.compareAndSet(true, false)) {
                answer.countDown()
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOLD_MS)
                while (host.closedBodies.get() == 0 && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
                answeredAtFence.set(host.closedBodies.get())
            }
        }
        try {
            spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
                val read = lease.views.first { it.contiguousPrefix >= HELD_BYTES }
                changeVersion()
                lease.role = AdmissionRole.ACTIVE
                assertTrue(asked.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                assertEquals("no answer has been taken yet", 0, host.closedBodies.get())
                armed.set(true)

                lease.discard(read)

                assertFalse("the discard reached its fence", armed.get())
                assertTrue("a restart answer was taken while the discard held its fence", answeredAtFence.get() > 0)
                assertEquals(read.transferId, lease.view.transferId)
                assertEquals(SpoolOutcome.Failed, lease.view.outcome)
            }
        } finally {
            answer.countDown()
        }
    }

    @Test
    fun `ending an attempt is one step, so a restart that lands inside it wins and one that comes after it does nothing (ADR 0237)`() = spoolTest {
        val spool = spool(temporary.newFolder())
        spool.open(request, AdmissionRole.NEXT_SWIPE) { restarted ->
            val read = restarted.views.first { it.contiguousPrefix >= HELD_BYTES }
            val claim = restarted.entry.state.value.claims.single().id

            val ended = restarted.entry.endAttempt(read.transferId) {
                restarted.entry.update { it.fallBack(claim) }
                SpoolFailure.Transport(IOException("late"))
            }

            assertFalse("the attempt it named was gone", ended)
            assertEquals(read.transferId + 1, restarted.view.transferId)
            assertNotEquals(SpoolOutcome.Failed, restarted.view.outcome)
        }
        spool.open(SpoolRequest("$URL?neighbour", emptyMap()), AdmissionRole.NEXT_SWIPE) { ended ->
            val read = ended.views.first { it.contiguousPrefix >= HELD_BYTES }
            val claim = ended.entry.state.value.claims.single().id

            assertTrue(ended.entry.endAttempt(read.transferId))
            ended.entry.update { it.fallBack(claim) }

            assertEquals(read.transferId, ended.view.transferId)
            assertEquals(SpoolOutcome.Failed, ended.view.outcome)
        }
    }

    @Test
    fun `a discard of a finished download that is not yet published ends it for its readers, and the next open downloads it again (ADR 0237)`() = spoolTest {
        val finished = CompletableDeferred<Unit>()
        val publish = CountDownLatch(1)
        val spool = spool(temporary.newFolder())
        try {
            spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
                launch(Dispatchers.Unconfined) {
                    lease.entry.state.first { it.outcome == SpoolOutcome.Complete }
                    finished.complete(Unit)
                    publish.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                }
                host.release()
                finished.await()
                assertNull("the download finished and is not published", lease.entry.finalFile.value)

                lease.discard(lease.view)

                val told = withTimeoutOrNull(TOLD_MS) {
                    try {
                        lease.awaitComplete()
                        null
                    } catch (gone: SpoolFailure) {
                        gone
                    }
                }
                assertNotNull("the reader was told the download is gone", told)
                publish.countDown()
            }
        } finally {
            publish.countDown()
        }
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            assertEquals(SpoolOrigin.STARTED, lease.origin)
            assertArrayEquals(first, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a download discarded before it started gives back its turn while its reader still holds the lease (ADR 0237)`() = spoolTest {
        val unstarted = ConcurrentLinkedQueue<Runnable>()
        val held = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                unstarted += block
            }
        }
        val admission = MediaAdmission()
        val spool = MediaSpool(
            temporary.newFolder(),
            host.client,
            scope = CoroutineScope(SupervisorJob() + held),
            stallMs = STALL_MS,
            admission = admission,
            drainMs = DRAIN_MS,
        )
        spool.open(request, AdmissionRole.NEXT_SWIPE) { lease ->
            assertEquals(SpoolOrigin.STARTED, lease.origin)
            assertEquals("the download has not started", 1, unstarted.size)
            assertFalse("it holds a turn", admission.idle)

            lease.discard(lease.view)
            generateSequence { unstarted.poll() }.forEach(Runnable::run)

            assertTrue("the turn came back", admission.idle)
            assertEquals(0, host.requests.size)
        }
    }

    private fun changeVersion() {
        host.bytes = second
        host.etag = "\"v2\""
    }

    private fun spool(directory: File, observer: SpoolLockObserver = SpoolLockObserver.None) = MediaSpool(
        directory,
        host.client,
        scope = scope,
        stallMs = STALL_MS,
        admission = MediaAdmission(),
        drainMs = DRAIN_MS,
        observer = observer,
    )

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private companion object {
        const val MIB = 1024 * 1024
        const val HELD_BYTES = 64L * 1024
        const val STALL_MS = 10_000L
        const val DRAIN_MS = 100L
        const val POLL_MS = 5L
        const val TOLD_MS = 5_000L
        const val TIMEOUT_MS = 30_000L
    }
}
