package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolDiscardTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val broken = gif(SMALL, seed = 1)
    private val repaired = gif(SMALL, seed = 2)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a discard with no lease open deletes the file at once, and the next open downloads it again (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val directory = temporary.newFolder()
        val spool = spool(host, directory)
        val (entry, transferId, file) = spool.open(request, AdmissionRole.ACTIVE) { lease -> Triple(lease.entry, lease.view.transferId, lease.awaitComplete()) }
        host.bytes = repaired

        spool.discard(entry, transferId)

        assertFalse(file.exists())
        assertNull(spool.audit().entries[request.key])
        val (origin, bytes) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }
        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `a discard while a reader holds the file keeps its bytes for that reader and its path, and the next open downloads the repaired file beside it (ADR 0237)`() =
        spoolTest {
            val host = ScriptedMediaHost(broken)
            val directory = temporary.newFolder()
            val spool = spool(host, directory)
            val (reader, held, release) = holdComplete(spool)
            val file = reader.awaitComplete()
            host.bytes = repaired

            reader.discard()

            assertArrayEquals("a path consumer can still reopen its file", broken, file.readBytes())
            assertArrayEquals("the open reader still reads its bytes", broken, ByteArray(broken.size).also { reader.read(reader.view, 0, it) })
            assertNull("the doomed entry left the map", spool.audit().entries[request.key])
            val (origin, replacement) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete() }
            assertEquals(SpoolOrigin.STARTED, origin)
            assertNotEquals(file, replacement)
            assertArrayEquals(repaired, replacement.readBytes())
            assertArrayEquals(broken, file.readBytes())
            assertEquals(2, host.wholeRequests)

            release.complete(Unit)
            held.await()
            until { !file.exists() }
            assertEquals(replacement, spool.audit().entries[request.key]?.finalFile?.value)
            assertEquals(listOf(replacement.name), directory.list().orEmpty().toList())
        }

    @Test
    fun `a discard that names a replaced entry or an earlier transfer changes nothing (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val spool = spool(host, temporary.newFolder())
        val (entry, transferId) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry to lease.view.transferId }

        spool.discard(entry, transferId + 1)
        assertArrayEquals("another transfer of the entry is not this file", broken, requireNotNull(spool.audit().entries[request.key]?.finalFile?.value).readBytes())
        spool.discard(entry, transferId)
        host.bytes = repaired
        val current = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry }
        spool.discard(entry, transferId)

        assertSame(current, spool.audit().entries[request.key])
        assertArrayEquals(repaired, requireNotNull(spool.audit().entries[request.key]?.finalFile?.value).readBytes())
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `discarding a running download ends it for its readers, restarts from byte 0 beside the doomed part, never resumes that part and deletes it at the last close (ADR 0237)`() =
        spoolTest {
            val host = ScriptedMediaHost(gif(MIB), bytesPerSecond = PACED_BYTES_PER_S)
            val admission = MediaAdmission()
            val directory = temporary.newFolder()
            val spool = spool(host, directory, admission, SpoolBudget(maxFiles = 1))
            val leased = CompletableDeferred<SpoolLease>()
            val release = CompletableDeferred<Unit>()
            val reader = scope.async {
                spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                    leased.complete(lease)
                    val failure = runCatching { lease.awaitComplete() }.exceptionOrNull()
                    release.await()
                    failure
                }
            }
            val lease = leased.await()
            lease.views.first { it.contiguousPrefix > 0 }
            val doomedPart = lease.entry.part(lease.view.transferId)
            assertTrue(doomedPart.isFile)

            lease.discard()

            assertEquals(SpoolOutcome.Failed, lease.entry.state.value.outcome)
            val requestsBefore = host.requests.size
            val (origin, file) = spool.open(request, AdmissionRole.ACTIVE) { next -> next.origin to next.awaitComplete() }
            assertEquals(SpoolOrigin.STARTED, origin)
            assertArrayEquals(host.bytes, file.readBytes())
            val restarted = host.requests.drop(requestsBefore)
            assertTrue("the new transfer starts from byte 0: $restarted", restarted.first().header("Range").let { it == null || it.startsWith("bytes=0-") })
            assertTrue("the doomed part stays while its reader is open", doomedPart.isFile)
            assertTrue("the budget never counts the doomed part as the key's entry", file.isFile)

            release.complete(Unit)
            assertTrue(reader.await() is SpoolFailure.Transport)
            until { !doomedPart.exists() }
            assertEquals(listOf(file.name), directory.list().orEmpty().toList())
            spool.awaitQuiescent()
            until { admission.idle }
        }

    @Test
    fun `after process death a doomed file and its replacement beside it are never served and leave nothing behind (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val directory = temporary.newFolder()
        val dying = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val first = spool(host, directory, owner = dying, clock = { NEAR_EPOCH_MS })
        val (reader, _, _) = holdComplete(first, dying)
        host.bytes = repaired
        reader.discard()
        val beside = first.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        assertTrue("the replacement sits beside the doomed file", beside.isFile && File(directory, request.key).isFile && beside.name != request.key)
        host.bytes = gif(SMALL, seed = 3)

        val restarted = spool(host, directory, clock = { NEAR_EPOCH_MS })

        val (origin, file) = restarted.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete() }
        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(host.bytes, file.readBytes())
        assertEquals(listOf(request.key), directory.list().orEmpty().toList())
        dying.cancel()
    }

    @Test
    fun `a clear keeps a doomed file a reader holds and counts its bytes until the last close, which deletes it (ADR 0108, 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val directory = temporary.newFolder()
        val spool = spool(host, directory)
        val (reader, held, release) = holdComplete(spool)
        val file = reader.awaitComplete()
        reader.discard()

        spool.clear()

        assertTrue(file.isFile)
        assertEquals(broken.size.toLong(), spool.byteCount())
        release.complete(Unit)
        held.await()
        until { spool.byteCount() == 0L }
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `retention never counts a doomed file a reader still holds on the current page, so the files the budget fits stay (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val spool = spool(host, temporary.newFolder(), budget = SpoolBudget(maxFiles = 1))
        val (reader, held, release) = holdComplete(spool)
        reader.discard()
        spool.markCurrent(listOf(request.key))
        val neighbour = SpoolRequest("$URL?neighbour", emptyMap())

        spool.open(neighbour, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }

        spool.awaitQuiescent()
        assertNotNull("the neighbour is the only file retention counts", spool.keptFile(neighbour.key))
        release.complete(Unit)
        held.await()
    }

    @Test
    fun `a discard runs a retention pass when it ends (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val spool = spool(host, temporary.newFolder(), budget = SpoolBudget(maxFiles = 1))
        val neighbours = listOf(SpoolRequest("$URL?first", emptyMap()), SpoolRequest("$URL?second", emptyMap()))
        spool.markCurrent((neighbours + request).map(SpoolRequest::key))
        val (entry, transferId) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry to lease.view.transferId }
        neighbours.forEach { neighbour -> spool.open(neighbour, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() } }
        spool.awaitQuiescent()
        spool.markCurrent(emptyList())
        assertEquals(2, neighbours.count { spool.keptFile(it.key) != null })

        spool.discard(entry, transferId)

        spool.awaitQuiescent()
        assertNull(spool.keptFile(request.key))
        assertEquals("the pass at the discard's end brought the spool back within budget", 1, neighbours.count { spool.keptFile(it.key) != null })
    }

    @Test
    fun `after process death a doomed file marked stale in a directory where nothing can be created is never served (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val directory = temporary.newFolder()
        val dying = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val (reader, _, _) = holdComplete(spool(host, directory, owner = dying, clock = { NEAR_EPOCH_MS }), dying)
        try {
            directory.setWritable(false)
            assumeFalse(directory.canWrite())
            reader.discard()
        } finally {
            directory.setWritable(true)
        }
        host.bytes = repaired

        val (origin, bytes) = spool(host, directory, clock = { NEAR_EPOCH_MS }).open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }

        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
        dying.cancel()
    }

    @Test
    fun `after process death a doomed file that cannot be deleted is never adopted, and the next open that can delete it does (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val directory = temporary.newFolder()
        val dying = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val (reader, _, _) = holdComplete(spool(host, directory, owner = dying, clock = { NEAR_EPOCH_MS }), dying)
        reader.discard()
        host.bytes = repaired
        val restarted = spool(host, directory, clock = { NEAR_EPOCH_MS })
        val served = try {
            directory.setWritable(false)
            assumeFalse(directory.canWrite())
            runCatching { restarted.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete().readBytes() } }.getOrNull().also {
                restarted.awaitQuiescent()
            }
        } finally {
            directory.setWritable(true)
        }
        assertFalse("the stale file was served", served.contentEquals(broken))
        assertTrue("the stale file could not be deleted", File(directory, request.key).isFile)

        val (origin, bytes) = restarted.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }

        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
        assertEquals(listOf(request.key), directory.list().orEmpty().toList())
        dying.cancel()
    }

    @Test
    fun `a doomed entry keeps its files from a new open until its burial ends, so the burial never deletes the replacement (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val armed = AtomicBoolean(false)
        val paused = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.FENCE && armed.compareAndSet(true, false)) {
                paused.complete(Unit)
                resume.await()
            }
        }
        val spool = spool(host, temporary.newFolder(), observer = observer)
        val (reader, held, release) = holdComplete(spool)
        reader.discard()
        host.bytes = repaired
        val replacement = try {
            armed.set(true)
            release.complete(Unit)
            paused.await()
            val leased = CompletableDeferred<Unit>()
            val keep = CompletableDeferred<Unit>()
            val replacement = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    lease.awaitComplete()
                    leased.complete(Unit)
                    keep.await()
                    lease.awaitComplete().readBytes()
                }
            }
            leased.await()
            resume.countDown()
            held.await()
            keep.complete(Unit)
            replacement.await()
        } finally {
            resume.countDown()
        }

        assertArrayEquals(repaired, replacement)
        val (origin, bytes) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }
        assertEquals(SpoolOrigin.COMPLETE, origin)
        assertArrayEquals(repaired, bytes)
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `a timed-out drain that drops a published entry deletes its file, and a later discard of it changes nothing (ADR 0237)`() = spoolTest {
        assertDroppedEntryDiscarded(Drop.LATER)
    }

    @Test
    fun `a discard that arrives after a timed-out drain dropped the published entry but before the drain ended still deletes the file (ADR 0237)`() =
        spoolTest {
            assertDroppedEntryDiscarded(Drop.AFTER_DROP)
        }

    @Test
    fun `a late discard of a dropped entry never touches the entry that downloads after it (ADR 0237)`() = spoolTest {
        assertDroppedEntryDiscarded(Drop.REPLACED)
    }

    @Test
    fun `a published replacement beside a doomed file that a timed-out drain dropped is deleted with it, so the next open downloads again (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val directory = temporary.newFolder()
        val spool = spool(host, directory)
        val (reader, held, release) = holdComplete(spool)
        reader.discard()
        host.apply {
            bytes = gif(MIB)
            holdWholeAfter = HELD_BYTES
            holdRanges = true
            ignoresCancel = true
        }
        val replacement = try {
            spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                until { host.heldBodies.get() > 0 }
                val entry = lease.entry
                entry.final.writeBytes(repaired)
                entry.publish(entry.update { SpoolState.complete(repaired.size.toLong(), it.policy).attach() }.transferId)
                entry.final
            }
        } finally {
            host.release()
        }
        assertNotEquals("the replacement sits beside the doomed file", request.key, replacement.name)
        assertNull("the timed-out drain dropped the replacement", spool.audit().entries[request.key])
        assertFalse("the drop deleted the replacement's file", replacement.exists())
        host.bytes = repaired

        val (origin, bytes) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }

        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
        release.complete(Unit)
        held.await()
    }

    @Test
    fun `a doomed entry's path stays its own after something else deletes the file, so its burial never deletes the replacement (ADR 0237)`() =
        spoolTest {
            val host = ScriptedMediaHost(broken)
            val directory = temporary.newFolder()
            val spool = spool(host, directory)
            val (reader, held, release) = holdComplete(spool)
            val doomedPath = reader.awaitComplete()
            reader.discard()
            assertTrue(doomedPath.delete())
            host.bytes = repaired

            val replacement = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            release.complete(Unit)
            held.await()
            spool.awaitQuiescent()

            assertNotEquals("the replacement never took the doomed path", doomedPath, replacement)
            assertArrayEquals(repaired, replacement.readBytes())
        }

    @Test
    fun `a late discard of an entry whose file was deleted never touches a later doomed entry at the same path (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val directory = temporary.newFolder()
        val spool = spool(host, directory)
        val (first, firstTransfer) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry to lease.view.transferId }
        spool.discard(first, firstTransfer)
        host.bytes = repaired
        val (reader, held, release) = holdComplete(spool)
        val file = reader.awaitComplete()
        assertEquals("the later entry took the same path", first.final, file)
        reader.discard()
        assertNull(spool.audit().entries[request.key])

        spool.discard(first, firstTransfer)

        assertArrayEquals("the doomed reader's file is untouched", repaired, file.readBytes())
        release.complete(Unit)
        held.await()
        until { !file.exists() }
    }

    @Test
    fun `a discard waiting on a drain that times out and drops the published entry still deletes the file (ADR 0237)`() = spoolTest {
        assertDroppedEntryDiscarded(Drop.PENDING)
    }

    @Test
    fun `a lease that closes while its running entry is being discarded never starts a drain, and the discard deletes the part (ADR 0237)`() =
        spoolTest {
            val host = ScriptedMediaHost(gif(MIB)).apply {
                holdWholeAfter = HELD_BYTES
                holdRanges = true
            }
            val directory = temporary.newFolder()
            val spool = spool(host, directory)
            val leased = CompletableDeferred<SpoolLease>()
            val close = CompletableDeferred<Unit>()
            val reader = scope.async {
                spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                    leased.complete(lease)
                    close.await()
                }
            }
            val lease = leased.await()
            until { host.heldBodies.get() > 0 }
            assertNull("the download is still running", lease.entry.state.value.outcome)
            val entered = CountDownLatch(1)
            val fence = CountDownLatch(1)
            val holder = thread { synchronized(lease.entry) { entered.countDown(); fence.await() } }
            entered.await()
            val discard = scope.async { lease.discard() }
            try {
                until { spool.audit().ops[request.key] == "DISCARD" && blockedCount(holder) > 0 }
                close.complete(Unit)
                reader.await()
                assertEquals("the close during the discard left the key to the discard", "DISCARD", spool.audit().ops[request.key])
            } finally {
                fence.countDown()
                host.release()
            }
            discard.await()
            spool.awaitQuiescent()
            assertEquals(0, spool.audit().doomed)
            assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
        }

    @Test
    fun `a discard that arrives while the entry drains takes effect when the drain keeps it, so the next open starts from byte 0 (ADR 0237)`() =
        spoolTest {
            val host = ScriptedMediaHost(gif(MIB)).apply {
                holdWholeAfter = HELD_BYTES
                holdRanges = true
                ignoresCancel = true
            }
            val directory = temporary.newFolder()
            val requested = CompletableDeferred<Unit>()
            val observer = SpoolLockObserver { site, _, _ -> if (site == SpoolLockSite.DISCARD) requested.complete(Unit) }
            val spool = spool(host, directory, drainMs = LONG_DRAIN_MS, observer = observer)
            val opened = CompletableDeferred<Pair<SpoolEntry, Long>>()
            val first = scope.async {
                spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                    until { host.heldBodies.get() > 0 }
                    opened.complete(lease.entry to lease.view.transferId)
                }
            }
            val (entry, transferId) = opened.await()
            until { spool.audit().ops[request.key] == "DRAIN" }
            val discard = scope.async { spool.discard(entry, transferId) }
            requested.await()
            assertEquals("the drain still holds the key when the discard arrives", "DRAIN", spool.audit().ops[request.key])
            assertFalse(discard.isCompleted)
            host.release()
            discard.await()
            first.await()
            assertNull(spool.audit().entries[request.key])
            assertEquals("the kept partial was deleted", emptyList<String>(), directory.list().orEmpty().toList())
            val requestsBefore = host.requests.size
            spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            assertNull("the next open did not resume the discarded part", host.requests[requestsBefore].header("Range"))
            spool.awaitQuiescent()
        }

    @Test
    fun `a clear that finds a drain waits for the discard it hands over before it returns (ADR 0108, 0237)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply {
            holdWholeAfter = HELD_BYTES
            holdRanges = true
            ignoresCancel = true
        }
        val directory = temporary.newFolder()
        val (requested, cleared) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
        val (armed, paused, resume) = Triple(AtomicBoolean(false), CompletableDeferred<Unit>(), CountDownLatch(1))
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.DISCARD) requested.complete(Unit)
            if (site == SpoolLockSite.CLEAR) cleared.complete(Unit)
            if (site == SpoolLockSite.FENCE && armed.compareAndSet(true, false)) {
                paused.complete(Unit)
                resume.await()
            }
        }
        val spool = spool(host, directory, drainMs = LONG_DRAIN_MS, observer = observer)
        val opened = CompletableDeferred<Pair<SpoolEntry, Long>>()
        val first = async {
            spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                until { host.heldBodies.get() > 0 }
                opened.complete(lease.entry to lease.view.transferId)
            }
        }
        val (entry, transferId) = opened.await()
        until { spool.audit().ops[request.key] == "DRAIN" }
        val discard = async { spool.discard(entry, transferId) }
        requested.await()
        armed.set(true)
        val clear = async { spool.clear() }
        try {
            cleared.await()
            host.release()
            paused.await()
            assertEquals("the drain handed the key to the discard", "DISCARD", spool.audit().ops[request.key])
            delay(SHORT_DRAIN_MS * 3)
            assertFalse("clear returned while the handed-over discard still owned the file", clear.isCompleted)
        } finally {
            resume.countDown()
            host.release()
        }
        clear.await()
        discard.await()
        first.await()
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    private enum class Drop { LATER, PENDING, AFTER_DROP, REPLACED }

    private suspend fun CoroutineScope.assertDroppedEntryDiscarded(mode: Drop) {
        val host = ScriptedMediaHost(gif(MIB)).apply {
            holdWholeAfter = HELD_BYTES
            holdRanges = true
            ignoresCancel = true
        }
        val directory = temporary.newFolder()
        val armed = AtomicBoolean(false)
        val paused = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val requested = CompletableDeferred<Unit>()
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.DISCARD) requested.complete(Unit)
            if (site == SpoolLockSite.DROP && armed.compareAndSet(true, false)) {
                paused.complete(Unit)
                resume.await()
            }
        }
        val spool = spool(host, directory, drainMs = if (mode == Drop.PENDING) PENDING_DRAIN_MS else SHORT_DRAIN_MS, observer = observer)
        val published = CompletableDeferred<Pair<SpoolEntry, Long>>()
        val first = async {
            spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                until { host.heldBodies.get() > 0 }
                val entry = lease.entry
                entry.final.writeBytes(broken)
                val state = entry.update { SpoolState.complete(broken.size.toLong(), it.policy).attach() }
                entry.publish(state.transferId)
                armed.set(mode == Drop.AFTER_DROP)
                published.complete(entry to state.transferId)
            }
        }
        val (entry, transferId) = published.await()
        try {
            when (mode) {
                Drop.PENDING -> {
                    until { spool.audit().ops[request.key] == "DRAIN" }
                    val discard = async { spool.discard(entry, transferId) }
                    requested.await()
                    assertSame("the discard reached the drain before it dropped the entry", entry, spool.audit().entries[request.key])
                    discard.await()
                    first.await()
                }
                Drop.AFTER_DROP -> {
                    paused.await()
                    assertNull("the drain dropped the entry", spool.audit().entries[request.key])
                    assertEquals("the drain still holds the key", "DRAIN", spool.audit().ops[request.key])
                    val discard = async { spool.discard(entry, transferId) }
                    requested.await()
                    resume.countDown()
                    discard.await()
                    first.await()
                }
                Drop.LATER, Drop.REPLACED -> {
                    first.await()
                    assertNull("the timed-out drain dropped the entry", spool.audit().entries[request.key])
                    assertFalse("the drop deleted the entry's file", entry.final.exists())
                }
            }
        } finally {
            resume.countDown()
            host.release()
        }
        if (mode == Drop.REPLACED) {
            host.bytes = repaired
            val (origin, bytes) = spool.open(request, AdmissionRole.ACTIVE) { lease ->
                lease.awaitComplete()
                spool.discard(entry, transferId)
                lease.origin to lease.awaitComplete().readBytes()
            }
            assertEquals("the next open downloaded again", SpoolOrigin.STARTED, origin)
            assertArrayEquals(repaired, bytes)
            assertNotNull("the late discard left the new entry alone", spool.audit().entries[request.key])
            return
        }
        if (mode == Drop.LATER) spool.discard(entry, transferId)
        assertFalse("the discard deleted the dropped entry's file", entry.final.exists())
        host.bytes = repaired
        val (origin, bytes) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }
        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
    }

    private suspend fun holdComplete(spool: MediaSpool, owner: CoroutineScope = scope): Triple<SpoolLease, Deferred<Unit>, CompletableDeferred<Unit>> {
        val leased = CompletableDeferred<SpoolLease>()
        val release = CompletableDeferred<Unit>()
        val held = owner.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                lease.awaitComplete()
                leased.complete(lease)
                release.await()
            }
        }
        return Triple(leased.await(), held, release)
    }

    private fun spool(
        host: ScriptedMediaHost,
        directory: File,
        admission: MediaAdmission = MediaAdmission(),
        budget: SpoolBudget = SpoolBudget(),
        drainMs: Long = SHORT_DRAIN_MS,
        observer: SpoolLockObserver = SpoolLockObserver.None,
        owner: CoroutineScope = scope,
        clock: () -> Long = System::currentTimeMillis,
    ) = MediaSpool(
        directory,
        host.client,
        budget = budget,
        clock = clock,
        scope = owner,
        stallMs = STALL_MS,
        admission = admission,
        drainMs = drainMs,
        observer = observer,
    )

    private fun blockedCount(holder: Thread): Int =
        ManagementFactory.getThreadMXBean().dumpAllThreads(true, false).count { info ->
            info.threadState == Thread.State.BLOCKED && info.lockOwnerId == holder.id
        }

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val SMALL = 4_000
        const val MIB = 1024 * 1024
        const val PACED_BYTES_PER_S = 1_000_000L
        const val STALL_MS = 10_000L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        const val HELD_BYTES = 64L * 1024
        const val SHORT_DRAIN_MS = 100L
        const val LONG_DRAIN_MS = 60_000L
        const val PENDING_DRAIN_MS = 1_000L
        const val NEAR_EPOCH_MS = 1_000L
    }
}
