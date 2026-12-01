package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolQuiescencePropertyTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `seeded random opens, cancels, closes, completions, failures and clears always settle within budget with every file tracked and nothing held (ADR 0233, 0236)`() {
        val steered = (0 until SEEDS).count { seed -> runBlocking(Dispatchers.IO) { withTimeout(SCRIPT_MS) { QuiescenceScript(seed, temporary.newFolder()).run() } } }
        assertTrue("only $steered of $SEEDS scripts reached the forced skip-a-held-victim schedule over budget", steered >= MIN_STEERED)
    }

    private companion object {
        const val SEEDS = 200
        const val SCRIPT_MS = 20_000L
        const val MIN_STEERED = SEEDS / 4
    }
}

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
    @Volatile private var steer: SpoolLockObserver? = null
    private val observer = SpoolLockObserver { site, waitNanos, holdNanos ->
        steer?.locked(site, waitNanos, holdNanos)
        if (site == SpoolLockSite.KEY || site == SpoolLockSite.DETACH || site == SpoolLockSite.RETAIN) {
            val pause = synchronized(jitter) { if (jitter.nextInt(JITTER_ONE_IN) == 0) jitter.nextLong(1, JITTER_MS) else 0L }
            if (pause > 0) Thread.sleep(pause)
        }
    }
    private val spool = MediaSpool(
        directory, client, budget = budget, scope = scope, stallMs = STALL_MS, admission = admission, drainMs = DRAIN_MS, observer = observer,
    )
    private val handles = ArrayList<Pair<Job, CompletableDeferred<Unit>>>()
    private val jobs = ArrayList<Job>()

    private enum class Mode { HOLD, SERVE, FAIL }

    suspend fun run(): Boolean {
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
        val steered = withTimeoutOrNull(STEER_MS) { skipAVictimHeldByAnOpenThatLeaves(current) } == true
        quiesce()
        try {
            assertSettled(previous, current)
        } finally {
            scope.cancel()
        }
        return steered
    }

    private suspend fun quiesce() {
        jobs.joinAll()
        until { scope.coroutineContext[Job]!!.children.all(Job::isCompleted) }
    }

    private suspend fun skipAVictimHeldByAnOpenThatLeaves(current: Set<String>): Boolean {
        val held = onDisk()
        val fresh = requests.filterNot(held::contains).randomOrNull(random) ?: return false
        val victim = held.filterNot { it.key in current }.randomOrNull(random) ?: return false
        val close = CompletableDeferred<Unit>()
        jobs += scope.launch { spool.open(fresh, AdmissionRole.ACTIVE, { file -> file.writeBytes(bodies.getValue(fresh.url)); true }) { close.await() } }
        until { spool.tracked()[fresh.key]?.leases?.value?.isNotEmpty() == true }
        val holding = CountDownLatch(1)
        val unhold = CountDownLatch(1)
        val deciding = CountDownLatch(1)
        val decided = CountDownLatch(1)
        val detaches = AtomicInteger()
        steer = SpoolLockObserver { site, _, _ ->
            when (site) {
                SpoolLockSite.CURRENT -> { holding.countDown(); unhold.await() }
                SpoolLockSite.DETACH -> if (detaches.incrementAndGet() == 1) {
                    scope.launch { spool.markCurrent(current) }
                    Thread.sleep(ORDER_MS)
                }
                SpoolLockSite.RETAIN -> if (deciding.count > 0) { deciding.countDown(); decided.await() }
                else -> Unit
            }
        }
        try {
            close.complete(Unit)
            until { holding.count == 0L && fresh.key !in spool.busyKeys() }
            delay(ORDER_MS)
            val reopen = scope.launch { spool.open(victim, AdmissionRole.ACTIVE) { } }.also(jobs::add)
            until { victim.key in spool.busyKeys() }
            unhold.countDown()
            until { deciding.count == 0L }
            val onDisk = directory.listFiles().orEmpty().filter(File::isFile)
            val pressed = onDisk.size > BUDGET_FILES || onDisk.sumOf(File::length) > BUDGET_BYTES
            reopen.cancel()
            until { victim.key !in spool.busyKeys() }
            return pressed
        } finally {
            steer = null
            unhold.countDown()
            decided.countDown()
        }
    }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private fun leaveFilesFromAnEarlierRun(): Set<String> {
        directory.mkdirs()
        return requests.shuffled(random).take(random.nextInt(BUDGET_FILES + 1)).map { request ->
            File(directory, request.key).apply {
                writeBytes(bodies.getValue(request.url))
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
            10 -> jobs += scope.launch { spool.clear() }
            11 -> scope.launch { spool.clear() }.also(jobs::add).also { delay(random.nextLong(CANCEL_WITHIN_MS)) }.cancel()
            else -> delay(random.nextLong(PAUSE_MS))
        }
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
                file.writeBytes(bodies.getValue(request.url))
                true
            }
        }
        val job = scope.launch {
            try {
                spool.open(request, role, seed) { close.await() }
            } catch (_: IOException) {
                close.await()
            }
        }
        jobs += job
        return job to close
    }

    private suspend fun assertSettled(previous: Set<String>, current: Set<String>) {
        val label = "seed $seed"
        assertEquals("$label: no key lock is left", emptySet<String>(), spool.busyKeys())
        assertTrue("$label: no admission turn or waiter is left", admission.idle)
        val tracked = spool.tracked()
        tracked.forEach { (key, entry) ->
            val outcome = entry.state.value.outcome
            assertTrue("$label: idle entry $key failed ($outcome) but stayed", outcome != SpoolOutcome.Failed && outcome != SpoolOutcome.TooLarge)
            assertTrue("$label: settled entry $key still has a lease or a claim", entry.leases.value.isEmpty() && entry.state.value.claims.isEmpty())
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
        val within = files.size <= budget.maxFiles && files.sumOf(File::length) <= budget.maxBytes
        assertTrue("$label: ${files.map { "${it.name}=${it.length()}" }} is over budget with a key that is not current", within || current.containsAll(survivors))
    }

    private fun serve(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url.toString()
        while (modes.getOrDefault(url, Mode.HOLD) == Mode.HOLD) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            Thread.sleep(POLL_MS)
        }
        val failing = modes[url] == Mode.FAIL
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(if (failing) HTTP_NOT_FOUND else HTTP_OK)
            .message("")
            .header("ETag", "\"q\"")
            .body((if (failing) ByteArray(0) else bodies.getValue(url)).toResponseBody("image/gif".toMediaType()))
            .build()
    }

    private companion object {
        const val KEYS = 4
        const val STEPS = 16
        const val OPERATIONS = 14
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
        const val ORDER_MS = 20L
        const val JITTER_ONE_IN = 2
        const val JITTER_MS = 6L
        const val HTTP_OK = 200
        const val HTTP_NOT_FOUND = 404
        val ROLES = listOf(AdmissionRole.ACTIVE, AdmissionRole.VISIBLE_CARD, AdmissionRole.DISTANT_PREFETCH)
    }
}
