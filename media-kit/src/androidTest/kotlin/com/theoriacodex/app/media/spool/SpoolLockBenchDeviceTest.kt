package com.theoriacodex.app.media.spool

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpoolLockBenchDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()

    @Test
    fun goodNetworkFling() = fling("good-network", slowDnsMs = 0)

    @Test
    fun slowDnsCancelledDownloadFling() = fling("slow-dns", slowDnsMs = SLOW_DNS_MS)

    @Test
    fun clearSixtyFourIdleKeys() = runBlocking<Unit> {
        assumeTrue("Pass -e $OPT_IN true to run the spool lock bench", arguments.getString(OPT_IN) == "true")
        val context = instrumentation.targetContext
        val root = File(context.cacheDir, "spool-lock-bench-clear").apply { deleteRecursively(); mkdirs() }
        val payload = gifBytes(CLEAR_FIXTURE_BYTES, seed = 7)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val samples = Collections.synchronizedList(ArrayList<Long>())
        val observer = SpoolLockObserver { site, waitNanos, holdNanos ->
            if (site == SpoolLockSite.CLEAR) samples.add(waitNanos + holdNanos)
        }
        val spool = MediaSpool(File(root, "spool"), OkHttpClient(), SpoolPolicy(maxBytes = MAX_GIF_BYTES), scope = scope, admission = MediaAdmission(), observer = observer)
        repeat(CLEAR_KEYS) { index ->
            spool.open(SpoolRequest(url(index), emptyMap()), AdmissionRole.VISIBLE_CARD, seed = { file -> file.writeBytes(payload); true }) { }
        }
        val expectedBytes = CLEAR_KEYS.toLong() * CLEAR_FIXTURE_BYTES
        val beforeBytes = spool.byteCount()
        check(beforeBytes == expectedBytes) { "clear-64 expected $expectedBytes bytes before clear, found $beforeBytes" }
        val started = System.nanoTime()
        spool.clear()
        val elapsedNanos = System.nanoTime() - started
        val remaining = spool.byteCount()
        scope.cancel()
        val label = arguments.getString(LABEL) ?: "unlabelled"
        val report = JSONObject().apply {
            put("scenario", "clear-64")
            put("label", label)
            put("keys", CLEAR_KEYS)
            put("elapsed_ms", elapsedNanos / NANOS_PER_MS)
            put("remaining_bytes", remaining)
            put("clear_lock_calls", samples.size)
        }
        File(context.filesDir, "spool-lock-bench-clear-64-$label.json").writeText(report.toString())
        Log.i(TAG, "scenario=clear-64 label=$label elapsed_ms=${elapsedNanos / NANOS_PER_MS} remaining=$remaining lock_calls=${samples.size}")
        check(remaining == 0L) { "clear-64 left $remaining bytes on disk" }
    }

    private fun fling(scenario: String, slowDnsMs: Long) = runBlocking<Unit> {
        assumeTrue("Pass -e $OPT_IN true to run the spool lock bench", arguments.getString(OPT_IN) == "true")
        val context = instrumentation.targetContext
        val root = File(context.cacheDir, "spool-lock-bench").apply { deleteRecursively(); mkdirs() }
        val origin = File(root, "origin").apply { mkdirs() }
        val fixtures = List(KEYS) { index -> File(origin, "$index").apply { writeBytes(gifBytes(SIZES[index % SIZES.size], index)) } }
        val coil = File(root, "coil").apply { mkdirs() }
        fixtures.forEachIndexed { index, file -> if (index % SEEDED_EVERY == 0) file.copyTo(File(coil, "$index")) }
        val samples = ConcurrentHashMap<String, MutableList<Long>>()
        val record = { name: String, nanos: Long -> samples.getOrPut(name) { Collections.synchronizedList(ArrayList()) }.add(nanos) }
        val observer = SpoolLockObserver { site, waitNanos, holdNanos ->
            val name = site.name.lowercase()
            if (site == SpoolLockSite.SEED || site == SpoolLockSite.DRAIN || site == SpoolLockSite.FENCE || site == SpoolLockSite.DROP) {
                record("${name}_work", holdNanos)
            } else {
                record("${name}_wait", waitNanos)
                record("${name}_hold", holdNanos)
            }
        }
        val host = BenchHost(fixtures, slowDnsMs)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val spool = MediaSpool(File(root, "spool"), host.client, SpoolPolicy(maxBytes = MAX_GIF_BYTES), scope = scope, admission = MediaAdmission(), observer = observer)
        val failures: MutableList<String> = Collections.synchronizedList(ArrayList())
        val cards = ArrayDeque<Job>()
        val preloads = HashMap<Int, Job>()
        val all = ArrayList<Job>()
        fun open(index: Int, role: AdmissionRole): Job = scope.launch {
            val asked = System.nanoTime()
            val seed = { file: File -> File(coil, "$index").takeIf(File::isFile)?.copyTo(file, overwrite = true) != null }
            try {
                spool.open(SpoolRequest(url(index), emptyMap()), role, seed) { lease ->
                    record(if (role.onScreen) "card_open_to_lease" else "preload_open_to_lease", System.nanoTime() - asked)
                    lease.awaitComplete()
                    awaitCancellation()
                }
            } catch (failure: IOException) {
                failures.add("${failure.javaClass.simpleName}: ${failure.message}")
            }
        }.also(all::add)
        val path = (0 until KEYS) + (KEYS - 2 downTo KEYS - BACK)
        path.forEachIndexed { step, index ->
            val forward = step < KEYS
            preloads.remove(index)?.cancel()
            cards.addLast(open(index, AdmissionRole.VISIBLE_CARD))
            if (cards.size > VISIBLE) cards.removeFirst().cancel()
            val ahead = (1..PRELOAD).map { if (forward) index + it else index - it }.filter { it in 0 until KEYS }.toSet()
            preloads.keys.filterNot(ahead::contains).forEach { preloads.remove(it)?.cancel() }
            ahead.filterNot(preloads::containsKey).forEach { preloads[it] = open(it, AdmissionRole.DISTANT_PREFETCH) }
            delay(STEP_MS)
        }
        all.forEach(Job::cancel)
        withTimeoutOrNull(WIND_DOWN_MS) { all.joinAll() }
        val unfinished = all.count { !it.isCompleted }
        scope.cancel()
        val label = arguments.getString(LABEL) ?: "unlabelled"
        val report = report(scenario, label, slowDnsMs, host, samples).apply {
            put("opens", all.size)
            put("unfinished", unfinished)
            put("failures", JSONArray(synchronized(failures) { failures.toList() }))
            put("slow_lookups", host.slowLookups)
        }
        File(context.filesDir, "spool-lock-bench-$scenario-$label.json").writeText(report.toString())
        Log.i(TAG, "scenario=$scenario label=$label opens=${all.size} unfinished=$unfinished failures=${failures.size} ${report.getJSONObject("summary")}")
        check(unfinished == 0 && failures.isEmpty()) { "The bench run is incomplete: $unfinished opens never ended, failures $failures" }
        check(slowDnsMs == 0L || host.slowLookups > 0) { "The slow-DNS run made no slow lookup" }
    }

    private fun report(scenario: String, label: String, slowDnsMs: Long, host: BenchHost, samples: Map<String, List<Long>>) = JSONObject().apply {
        put("scenario", scenario)
        put("label", label)
        put("conditions", "keys=$KEYS sizes=${SIZES.joinToString("/")} seededEvery=$SEEDED_EVERY step=${STEP_MS}ms visible=$VISIBLE preload=$PRELOAD " +
            "back=$BACK perConnection=${BYTES_PER_SECOND}B/s slowDns=${slowDnsMs}ms on every other key's first request")
        put("requests", host.requests.size)
        put("summary", JSONObject().apply { samples.toSortedMap().forEach { (name, values) -> put(name, summary(values)) } })
        put("raw", JSONObject().apply { samples.toSortedMap().forEach { (name, values) -> put(name, JSONArray(synchronized(values) { values.toList() })) } })
    }

    private fun summary(values: List<Long>): JSONObject {
        val sorted = synchronized(values) { values.sorted() }
        fun at(fraction: Double) = sorted[((sorted.size - 1) * fraction).toInt()] / NANOS_PER_MS
        return JSONObject().apply {
            put("n", sorted.size)
            put("p50_ms", at(P50))
            put("p99_ms", at(P99))
            put("max_ms", sorted.last() / NANOS_PER_MS)
        }
    }

    private class BenchHost(private val fixtures: List<File>, private val slowDnsMs: Long) {
        val requests: MutableList<String> = Collections.synchronizedList(ArrayList())
        private val resolved = Collections.synchronizedSet(HashSet<String>())
        private val slowLookupCount = AtomicInteger()
        val slowLookups: Int get() = slowLookupCount.get()

        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor(::serve)).build()

        private fun serve(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val host = request.url.host
            val index = host.substringBefore('.').removePrefix("g").toInt()
            requests += request.url.toString()
            if (slowDnsMs > 0 && index % 2 == 0 && resolved.add(host)) {
                slowLookupCount.incrementAndGet()
                lookUpIgnoringCancellation(slowDnsMs)
            }
            val file = fixtures[index]
            val size = file.length()
            val range = request.header("Range")?.takeIf { request.header("If-Range") == ETAG }?.removePrefix("bytes=")?.split('-')?.map(String::toLong)
            val start = range?.first() ?: 0L
            val length = range?.let { (first, last) -> last - first + 1 } ?: size
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(if (range != null) HTTP_PARTIAL else HTTP_OK)
                .message("")
                .header("Content-Type", "image/gif")
                .header("ETag", ETAG)
                .header("Accept-Ranges", "bytes")
                .apply { range?.let { (first, last) -> header("Content-Range", "bytes $first-$last/$size") } }
                .body(paced(chain, file, start, length).asResponseBody("image/gif".toMediaType(), length))
                .build()
        }

        private fun paced(chain: Interceptor.Chain, file: File, start: Long, length: Long) = object : ForwardingSource(file.source().buffer().apply { skip(start) }) {
            private var left = length

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (left == 0L) return -1
                if (chain.call().isCanceled()) throw IOException("Canceled")
                val chunk = minOf(byteCount, PACE_BYTES, left)
                Thread.sleep(chunk * MILLIS_PER_SECOND / BYTES_PER_SECOND)
                return super.read(sink, chunk).also { read -> if (read > 0) left -= read }
            }
        }.buffer()

        private fun lookUpIgnoringCancellation(ms: Long) {
            val until = System.nanoTime() + ms * NANOS_PER_MS.toLong()
            while (System.nanoTime() < until) {
                try {
                    Thread.sleep(maxOf(1L, (until - System.nanoTime()) / NANOS_PER_MS.toLong()))
                } catch (_: InterruptedException) {
                    Thread.interrupted()
                }
            }
        }
    }

    private companion object {
        const val TAG = "SpoolLockBench"
        const val OPT_IN = "spoolLockBench"
        const val LABEL = "spoolLockBenchLabel"
        const val KEYS = 48
        const val CLEAR_KEYS = 64
        const val CLEAR_FIXTURE_BYTES = 16 * 1024
        val SIZES = listOf(256 * 1024, 1024 * 1024, 4 * 1024 * 1024, 12 * 1024 * 1024)
        const val SEEDED_EVERY = 3
        const val VISIBLE = 3
        const val PRELOAD = 4
        const val BACK = 24
        const val STEP_MS = 150L
        const val SLOW_DNS_MS = 1_500L
        const val WIND_DOWN_MS = 10_000L
        const val MAX_GIF_BYTES = 64L * 1024 * 1024
        const val BYTES_PER_SECOND = 2_000_000L
        const val PACE_BYTES = 16L * 1024
        const val MILLIS_PER_SECOND = 1_000L
        const val NANOS_PER_MS = 1_000_000.0
        const val P50 = 0.5
        const val P99 = 0.99
        const val ETAG = "\"bench\""
        const val HTTP_OK = 200
        const val HTTP_PARTIAL = 206

        fun url(index: Int) = "https://g$index.bench.test/card.gif"

        fun gifBytes(size: Int, seed: Int): ByteArray = Random(seed).nextBytes(size).also { "GIF89a".toByteArray().copyInto(it) }
    }
}
