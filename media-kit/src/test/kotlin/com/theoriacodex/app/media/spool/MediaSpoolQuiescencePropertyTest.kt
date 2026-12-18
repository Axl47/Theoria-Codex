package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolQuiescencePropertyTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `seeded random operations settle within budget, track every file, hold nothing, never reattach a rejection and never serve one write under two identities (ADR 0233, 0236, 0237)`() {
        val runs = (0 until SEEDS).map { seed -> runBlocking(Dispatchers.IO) { withTimeout(SCRIPT_MS) { QuiescenceScript(seed, temporary.newFolder()).run() } } }
        val deletesCanFail = directoriesCanRefuseDeletes()
        Steered.entries.filter { it != Steered.REOPEN_AFTER_FAILED_DELETE || deletesCanFail }.forEach { schedule ->
            val reached = runs.count { schedule in it }
            assertTrue("only $reached of $SEEDS scripts reached the forced $schedule schedule", reached >= MIN_STEERED)
        }
    }

    private fun directoriesCanRefuseDeletes(): Boolean {
        val probe = temporary.newFolder()
        probe.setWritable(false)
        return !probe.canWrite().also { probe.setWritable(true) }
    }

    private companion object {
        const val SEEDS = 200
        const val SCRIPT_MS = 20_000L
        const val MIN_STEERED = SEEDS / 4
    }
}

private enum class Steered { SKIPPED_BUSY_OP_OVER_BUDGET, REOPEN_WHILE_THE_OLD_DRIVER_RAN, REOPEN_AFTER_FAILED_DELETE, REOPEN_ACROSS_BACKWARD_CLOCK }

private class QuiescenceScript(private val seed: Int, private val directory: File) {
    private val random = Random(seed)
    private val requests = List(KEYS) { SpoolRequest("https://q$it.test/a.gif", emptyMap()) }
    private val bodies = requests.associate { it.url to gif(random.nextInt(MIN_BYTES, MAX_BYTES), seed * KEYS + requests.indexOf(it)) }
    private val modes = ConcurrentHashMap<String, Mode>()
    private val client = OkHttpClient.Builder().addInterceptor(Interceptor(::serve)).build()
    private val budget = SpoolBudget(maxBytes = BUDGET_BYTES, maxFiles = BUDGET_FILES)
    private val admission = MediaAdmission()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jitter = Random(seed.inv())
    private val retentionClaims = AtomicLong()
    private val clockAheadMs = AtomicLong()
    private val turnClockBack = AtomicBoolean()
    private val observer = SpoolLockObserver { site, _, _ ->
        if (site == SpoolLockSite.CLEAR && snapshotting.compareAndSet(true, false)) {
            val audit = spool.audit()
            discardsAtSnapshot = audit.ops.filterValues { it == "DISCARD" }.mapValues { (key, _) -> audit.opEntries[key] }
        }
        if (site == SpoolLockSite.FENCE && turnClockBack.compareAndSet(true, false)) clockAheadMs.set(0)
        if (site == SpoolLockSite.RETAIN) retentionClaims.incrementAndGet()
        if (site == SpoolLockSite.KEY || site == SpoolLockSite.DETACH || site == SpoolLockSite.RETAIN) {
            val pause = synchronized(jitter) { if (jitter.nextInt(JITTER_ONE_IN) == 0) jitter.nextLong(1, JITTER_MS) else 0L }
            if (pause > 0) Thread.sleep(pause)
        }
    }
    private val spool: MediaSpool = MediaSpool(
        directory, client, budget = budget, clock = { System.currentTimeMillis() + clockAheadMs.get() }, scope = scope, stallMs = STALL_MS,
        admission = admission, drainMs = DRAIN_MS, observer = observer,
    )
    private val handles = ArrayList<Pair<Job, CompletableDeferred<Unit>>>()
    private val leases = java.util.Collections.synchronizedList(ArrayList<SpoolLease>())
    private val jobs = ArrayList<Job>()
    private val rejections = ConcurrentHashMap<Pair<SpoolEntry, Long>, Long>()
    private val moments = AtomicLong()
    private val reattached = java.util.Collections.synchronizedList(ArrayList<String>())
    private val looksAtIncomplete = java.util.Collections.synchronizedList(ArrayList<String>())
    private val discards = ArrayList<Job>()
    private val clears = ArrayList<Job>()
    private val clearedEarly = ArrayList<String>()
    private val snapshotting = AtomicBoolean()

    @Volatile private var discardsAtSnapshot: Map<String, SpoolEntry?> = emptyMap()
    private val writes = AtomicLong()
    private val endings = ConcurrentHashMap<String, CountDownLatch>()
    private val servers = ConcurrentHashMap<Long, Pair<SpoolEntry, Long>>()
    private val handedOver = java.util.Collections.synchronizedList(ArrayList<String>())

    private enum class Mode { HOLD, SERVE, FAIL }

    suspend fun run(): Set<Steered> {
        val previous = leaveFilesFromAnEarlierRun()
        val current = requests.shuffled(random).take(random.nextInt(2)).map(SpoolRequest::key).toSet()
        spool.markCurrent(current)
        repeat(STEPS) { step() }
        requests.forEach { modes.replace(it.url, Mode.HOLD, Mode.SERVE) }
        handles.forEach { (_, close) ->
            close.complete(Unit)
            cancelBeforeAttach(onDisk().randomOrNull(random) ?: requests.random(random))
        }
        onDisk().shuffled(random).forEach { request -> cancelBeforeAttach(request) }
        quiesce()
        val steered = withTimeoutOrNull(STEER_MS) { skipABusyPrepareOverBudget(current) } == true
        quiesce()
        return try {
            assertSettled(previous, current)
            val reached = setOfNotNull(
                Steered.SKIPPED_BUSY_OP_OVER_BUDGET.takeIf { steered },
                Steered.REOPEN_WHILE_THE_OLD_DRIVER_RAN.takeIf { reopenWhileTheOldDriverRan() },
                Steered.REOPEN_AFTER_FAILED_DELETE.takeIf { reopenAfterAFailedDelete() },
                Steered.REOPEN_ACROSS_BACKWARD_CLOCK.takeIf { reopenAcrossABackwardClock() },
            )
            assertEquals("seed $seed: a steered reopen served one write under a second identity", emptyList<String>(), handedOver.toList())
            reached
        } finally {
            directory.setWritable(true)
            scope.cancel()
        }
    }

    private suspend fun reopenWhileTheOldDriverRan(): Boolean {
        val request = requests.random(random)
        spool.markCurrent(setOf(request.key))
        spool.clear()
        quiesce()
        modes[request.url] = Mode.SERVE
        val ending = CountDownLatch(1).also { endings[request.url] = it }
        val publish = CountDownLatch(1)
        var publication: Thread? = null
        try {
            val (served, driver) = spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { lease.view.contiguousPrefix == bodies.getValue(request.url).size.toLong() }
                val held = CountDownLatch(1)
                publication = thread {
                    lease.entry.withMonitorForTest {
                        held.countDown()
                        publish.await(PUBLICATION_HELD_MS, TimeUnit.MILLISECONDS)
                    }
                }
                held.await()
                ending.countDown()
                until { lease.view.outcome == SpoolOutcome.Complete }
                (lease.entry to lease.view.transferId) to lease.entry.transfer
            }
            val stillRunning = driver?.isCompleted == false
            val attached = CompletableDeferred<Unit>()
            val reopening = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    attached.complete(Unit)
                    lease.awaitComplete()
                    checkServedOnlyByItsWriter(lease)
                    lease.entry to lease.view.transferId
                }
            }
            attached.await()
            publish.countDown()
            val reopened = reopening.await()
            quiesce()
            return stillRunning && reopened == served
        } finally {
            ending.countDown()
            publish.countDown()
            publication?.join()
        }
    }

    private suspend fun reopenAfterAFailedDelete(): Boolean {
        val request = requests.random(random)
        val (entry, transferId) = downloadAndClose(request) ?: return false
        val served = entry.final
        directory.setWritable(false)
        when (random.nextInt(REMOVALS)) {
            0 -> spool.clear()
            1 -> spool.discard(entry, transferId)
            else -> spool.open(request, AdmissionRole.ACTIVE) { lease ->
                lease.discard(lease.view)
                served.setLastModified(System.currentTimeMillis())
            }
        }
        quiesce()
        directory.setWritable(true)
        val survived = served.isFile && spool.audit().entries[request.key] == null
        open(request).also { (job, close) -> close.complete(Unit); job.join() }
        quiesce()
        return survived
    }

    private suspend fun reopenAcrossABackwardClock(): Boolean {
        val request = requests.random(random)
        downloadAndClose(request) ?: return false
        clockAheadMs.set(PAST_MAX_AGE_MS)
        turnClockBack.set(true)
        open(request).also { (job, close) -> close.complete(Unit); job.join() }
        quiesce()
        clockAheadMs.set(0)
        return !turnClockBack.getAndSet(false)
    }

    private suspend fun downloadAndClose(request: SpoolRequest): Pair<SpoolEntry, Long>? {
        spool.markCurrent(setOf(request.key))
        modes[request.url] = Mode.SERVE
        val served = spool.open(request, AdmissionRole.ACTIVE) { lease ->
            lease.awaitComplete()
            checkServedOnlyByItsWriter(lease)
            lease.entry to lease.view.transferId
        }
        quiesce()
        return served.takeIf { (entry, _) -> spool.audit().entries[request.key] === entry }
    }

    private suspend fun quiesce() {
        jobs.joinAll()
        spool.awaitQuiescent()
        until { scope.coroutineContext[Job]!!.children.all(Job::isCompleted) }
    }

    private suspend fun skipABusyPrepareOverBudget(current: Set<String>): Boolean {
        val held = onDisk()
        val fresh = requests.filterNot(held::contains).randomOrNull(random) ?: return false
        val existing = held.filterNot { it.key in current }.randomOrNull(random) ?: return false
        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val seedStarted = AtomicBoolean()
        val seed = { file: File ->
            if (seedStarted.compareAndSet(false, true)) {
                copying.countDown()
                finish.await()
            }
            file.writeBytes(marked(fresh.url))
            true
        }
        val opener = scope.launch { spool.open(fresh, AdmissionRole.ACTIVE, seed) { } }.also(jobs::add)
        val waiter = scope.launch { spool.open(fresh, AdmissionRole.ACTIVE, seed) { } }.also(jobs::add)
        try {
            until { copying.count == 0L }
            opener.cancel()
            val close = CompletableDeferred<Unit>()
            val keeper = scope.launch {
                spool.open(existing, AdmissionRole.ACTIVE, { file -> file.writeBytes(marked(existing.url)); true }) { close.await() }
            }.also(jobs::add)
            until { spool.audit().entries[existing.key]?.leases?.value?.isNotEmpty() == true }
            close.complete(Unit)
            keeper.join()
            until { spool.audit().retentionIdle && spool.audit().ops.keys == setOf(fresh.key) }
            val onDiskCount = directory.listFiles().orEmpty().count(File::isFile) + 1
            val onDiskBytes = directory.listFiles().orEmpty().filter(File::isFile).sumOf(File::length) + bodies.getValue(fresh.url).size
            val pressed = onDiskCount > BUDGET_FILES || onDiskBytes > BUDGET_BYTES
            waiter.cancel()
            finish.countDown()
            return pressed
        } finally {
            finish.countDown()
        }
    }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private fun leaveFilesFromAnEarlierRun(): Set<String> {
        directory.mkdirs()
        return requests.shuffled(random).take(random.nextInt(BUDGET_FILES + 1)).map { request ->
            File(directory, request.key).apply {
                writeBytes(marked(request.url))
                setLastModified(System.currentTimeMillis() - EARLIER_RUN_MS)
            }.name
        }.toSet()
    }

    private suspend fun step() {
        val request = requests.random(random)
        when (random.nextInt(OPERATIONS)) {
            in 0..3 -> handles += open(request)
            in 4..5 -> cancelBeforeAttach(request)
            in 6..7 -> handles.randomOrNull(random)?.let { (job, close) -> if (random.nextBoolean()) close.complete(Unit) else job.cancel() }
            8 -> modes[request.url] = Mode.SERVE
            9 -> modes[request.url] = Mode.FAIL
            10 -> jobs += scope.launch { spool.clear() }.also(clears::add)
            11 -> scope.launch { spool.clear() }.also(jobs::add).also(clears::add).also { delay(random.nextLong(CANCEL_WITHIN_MS)) }.cancel()
            12 -> cancelWaiterAtPublication(request)
            13 -> discardThroughALease(cancelWithin = null)
            14 -> discardThroughALease(cancelWithin = random.nextLong(CANCEL_WITHIN_MS))
            15 -> synchronized(leases) { leases.randomOrNull(random) }?.let { lease ->
                discards += scope.launch { spool.discard(lease.entry, lease.view.transferId + 1) }.also(jobs::add)
            }
            16 -> rejectAPastIdentity()
            17 -> clearAgainstRejections()
            in 18..19 -> handles += look(request)
            else -> delay(random.nextLong(PAUSE_MS))
        }
    }

    private fun rejectAPastIdentity() {
        val lease = synchronized(leases) { leases.randomOrNull(random) } ?: return
        val identity = lease.entry to lease.view.transferId
        lease.entry.reject(identity.second)
        rejections.putIfAbsent(identity, moments.incrementAndGet())
        if (random.nextBoolean()) discards += scope.launch { spool.discard(identity.first, identity.second) }.also(jobs::add)
    }

    private fun marked(url: String): ByteArray = bodies.getValue(url).copyOf().also { body ->
        ByteBuffer.wrap(body, body.size - Long.SIZE_BYTES, Long.SIZE_BYTES).putLong(writes.incrementAndGet())
    }

    private fun checkServedOnlyByItsWriter(lease: SpoolLease) {
        if (lease.entry.state.value.outcome != SpoolOutcome.Complete) return
        val view = lease.view
        val tail = view.totalLength?.minus(Long.SIZE_BYTES) ?: return
        val buffer = ByteArray(Long.SIZE_BYTES)
        if (runCatching { lease.read(view, tail, buffer) }.getOrNull() != Long.SIZE_BYTES) return
        val mark = ByteBuffer.wrap(buffer).long
        val identity = lease.entry to view.transferId
        val first = servers.putIfAbsent(mark, identity)
        if (first != null && first != identity) handedOver += "${lease.entry.key} bytes #$mark"
    }

    private suspend fun clearAgainstRejections() {
        discards.joinAll()
        clears.joinAll()
        until { spool.audit().activeClears == 0 }
        val claimsBefore = retentionClaims.get()
        discardsAtSnapshot = emptyMap()
        snapshotting.set(true)
        spool.clear()
        snapshotting.set(false)
        val audit = spool.audit()
        val retentionClaimed = retentionClaims.get() != claimsBefore
        val deleting = audit.ops.filter { (key, kind) ->
            kind == "PURGE" && !retentionClaimed ||
                kind == "DISCARD" && key in discardsAtSnapshot && discardsAtSnapshot[key] === audit.opEntries[key] && audit.opEntries[key]?.leases?.value.isNullOrEmpty()
        }
        if (deleting.isNotEmpty()) clearedEarly += deleting.toString()
    }

    private suspend fun discardThroughALease(cancelWithin: Long?) {
        val lease = synchronized(leases) { leases.randomOrNull(random) } ?: return
        val discard = scope.launch { lease.discard(lease.view) }.also(jobs::add).also(discards::add)
        if (cancelWithin != null) {
            delay(cancelWithin)
            discard.cancel()
        }
    }

    private suspend fun cancelWaiterAtPublication(request: SpoolRequest) {
        val first = open(request)
        val waiter = open(request)
        handles += first
        delay(random.nextLong(CANCEL_WITHIN_MS))
        waiter.first.cancel()
    }

    private fun onDisk(): List<SpoolRequest> {
        val keys = directory.listFiles().orEmpty().map { it.name.substringBefore('.') }.toSet()
        return requests.filter { it.key in keys }
    }

    private suspend fun cancelBeforeAttach(request: SpoolRequest) = open(request).first.also { delay(random.nextLong(CANCEL_WITHIN_MS)) }.cancel()

    private fun open(request: SpoolRequest): Pair<Job, CompletableDeferred<Unit>> {
        val close = CompletableDeferred<Unit>()
        val role = ROLES.random(random)
        val seeds = random.nextBoolean()
        val seedMs = random.nextLong(SEED_MS)
        val seed = { file: File ->
            seeds && run {
                Thread.sleep(seedMs)
                file.writeBytes(marked(request.url))
                true
            }
        }
        val job = scope.launch {
            val startedAt = moments.incrementAndGet()
            try {
                spool.open(request, role, seed) { lease ->
                    checkServedOnlyByItsWriter(lease)
                    rejections[lease.entry to lease.view.transferId]?.takeIf { it < startedAt }?.let { reattached += "${request.key}@${lease.view.transferId}" }
                    leases += lease
                    checkingUntilClosed(lease, close)
                }
            } catch (_: IOException) {
                close.await()
            }
        }
        jobs += job
        return job to close
    }

    private fun look(request: SpoolRequest): Pair<Job, CompletableDeferred<Unit>> {
        val close = CompletableDeferred<Unit>()
        val job = scope.launch {
            val startedAt = moments.incrementAndGet()
            spool.openIfComplete(request) { lease ->
                if (lease.entry.finalFile.value == null || lease.view.outcome != SpoolOutcome.Complete) looksAtIncomplete += request.key
                checkServedOnlyByItsWriter(lease)
                rejections[lease.entry to lease.view.transferId]?.takeIf { it < startedAt }?.let { reattached += "${request.key}@${lease.view.transferId}" }
                leases += lease
                close.await()
            }
        }
        jobs += job
        return job to close
    }

    private suspend fun checkingUntilClosed(lease: SpoolLease, close: CompletableDeferred<Unit>) = coroutineScope {
        val completion = launch {
            try {
                lease.awaitComplete()
                checkServedOnlyByItsWriter(lease)
            } catch (_: IOException) {
                return@launch
            }
        }
        try {
            close.await()
        } finally {
            completion.cancel()
            checkServedOnlyByItsWriter(lease)
        }
    }

    private suspend fun assertSettled(previous: Set<String>, current: Set<String>) {
        val label = "seed $seed"
        assertEquals("$label: an open started after a rejection attached to the rejected identity", emptyList<String>(), reattached.toList())
        assertEquals("$label: a look leased content that was not complete", emptyList<String>(), looksAtIncomplete.toList())
        assertEquals("$label: a clear returned while a discard or purge still owned a file", emptyList<String>(), clearedEarly)
        assertEquals("$label: complete bytes were served under a second identity", emptyList<String>(), handedOver.toList())
        assertEquals("$label: no in-flight op is left", emptySet<String>(), spool.audit().ops.keys)
        assertTrue("$label: retention runner is idle", spool.audit().retentionIdle)
        assertTrue("$label: no admission turn or waiter is left", admission.idle)
        assertEquals("$label: no doomed entry is left", 0, spool.audit().doomed)
        val marked = directory.listFiles().orEmpty().filter { it.lastModified() <= 0 }
        assertEquals("$label: no file marked stale by a discard is left", emptyList<File>(), marked)
        val tracked = spool.audit().entries
        tracked.forEach { (key, entry) ->
            val outcome = entry.state.value.outcome
            assertTrue("$label: idle entry $key failed ($outcome) but stayed", outcome != SpoolOutcome.Failed && outcome != SpoolOutcome.TooLarge)
            assertTrue(
                "$label: settled entry $key still has a lease, reader or claim",
                entry.leases.value.isEmpty() && entry.state.value.readers == 0 && entry.state.value.claims.isEmpty(),
            )
        }
        val files = directory.listFiles().orEmpty().filter(File::isFile)
        files.forEach { file ->
            val entry = tracked[file.name.substringBefore('.')]
            if (entry == null) {
                assertTrue("$label: ${file.name} is on disk but no entry tracks it", file.name in previous)
            } else {
                val expected = if (entry.state.value.outcome == SpoolOutcome.Complete) entry.final else entry.part(entry.state.value.transferId)
                assertEquals("$label: ${file.name} is not its entry's file", expected, file)
            }
        }
        val survivors = files.map { it.name.substringBefore('.') }.toSet()
        val withinDisk = files.size <= budget.maxFiles && files.sumOf(File::length) <= budget.maxBytes
        assertTrue("$label: ${files.map { "${it.name}=${it.length()}" }} is over disk budget with a key that is not current", withinDisk || current.containsAll(survivors))
        val withinTracked = tracked.size <= budget.maxFiles && tracked.values.sumOf { it.state.value.diskBytes } <= budget.maxBytes
        assertTrue("$label: tracked entries ${tracked.keys} exceed budget with a key that is not current", withinTracked || current.containsAll(tracked.keys))
    }

    private fun serve(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url.toString()
        while (modes.getOrDefault(url, Mode.HOLD) == Mode.HOLD) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            Thread.sleep(POLL_MS)
        }
        val failing = modes[url] == Mode.FAIL
        val type = "image/gif".toMediaType()
        val bytes = if (failing) ByteArray(0) else marked(url)
        val ending = endings.remove(url)
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(if (failing) HTTP_NOT_FOUND else HTTP_OK)
            .message("")
            .header("ETag", "\"q\"")
            .body(if (ending == null) bytes.toResponseBody(type) else heldAtItsEnd(bytes, ending).asResponseBody(type, -1))
            .build()
    }

    private fun heldAtItsEnd(bytes: ByteArray, ending: CountDownLatch) = object : ForwardingSource(Buffer().write(bytes)) {
        override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { read -> if (read < 0) ending.await() }
    }.buffer()

    private companion object {
        const val KEYS = 4
        const val STEPS = 16
        const val OPERATIONS = 22
        const val MIN_BYTES = 3_000
        const val MAX_BYTES = 6_000
        const val BUDGET_FILES = 2
        const val BUDGET_BYTES = 9_000L
        const val STALL_MS = 2_000L
        const val DRAIN_MS = 50L
        const val EARLIER_RUN_MS = 60_000L
        const val CANCEL_WITHIN_MS = 4L
        const val SEED_MS = 4L
        const val PAUSE_MS = 12L
        const val POLL_MS = 2L
        const val STEER_MS = 3_000L
        const val JITTER_ONE_IN = 2
        const val JITTER_MS = 6L
        const val REMOVALS = 3
        const val PUBLICATION_HELD_MS = 500L
        const val PAST_MAX_AGE_MS = 25 * 60 * 60_000L
        const val HTTP_OK = 200
        const val HTTP_NOT_FOUND = 404
        val ROLES = listOf(AdmissionRole.ACTIVE, AdmissionRole.VISIBLE_CARD, AdmissionRole.DISTANT_PREFETCH)
    }
}
