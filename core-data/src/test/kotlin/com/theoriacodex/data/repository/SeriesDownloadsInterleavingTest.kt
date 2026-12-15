package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeriesDownloadsInterleavingTest {
    @get:Rule val folder = TemporaryFolder()

    private val id = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/anime")
    private val entries = (1..ENTRIES).map { "/e$it" }

    @Test fun `queue, copies and staging stay consistent under random interleavings, removals, source switches and process death (ADR 0027, 0255, 0292, 0298)`() {
        var resumed = 0
        var yielded = 0
        var cutOff = 0
        SEEDS.forEach { seed ->
            runTest {
                val world = World(this, folder.newFolder("seed$seed"), seed)
                world.run()
                resumed += world.resumed
                yielded += world.yielded
                cutOff += world.cutOff
            }
        }
        assertTrue("no interleaving resumed a partial", resumed > 0)
        assertTrue("no interleaving made an automatic fetch yield", yielded > 0)
        assertTrue("no process death came between a switch's move and its removal", cutOff > 0)
    }

    private enum class Answer { COMPLETE, TRANSIENT, EXPIRED, DISK_FULL }

    private class Gate(val entry: String, val reply: CompletableDeferred<Answer> = CompletableDeferred())

    @OptIn(InternalCoroutinesApi::class)
    private class Freezable(private val inner: CoroutineDispatcher) : CoroutineDispatcher(), Delay {
        var frozen = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (!frozen) inner.dispatch(context, block)
        }

        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
            val handle = (inner as Delay).invokeOnTimeout(timeMillis, { continuation.resume(Unit) }, continuation.context)
            continuation.invokeOnCancellation { handle.dispose() }
        }
    }

    private inner class World(private val scope: TestScope, private val root: File, private val seed: Int) {
        private val random = Random(seed)
        private val trace = mutableListOf<String>()
        private var clock = 0L
        private val enqueued = HashMap<String, Long>()
        private val deleted = HashMap<String, Long>()
        private val removed = HashMap<String, Long>()
        private val uncertain = HashMap<String, Long>()
        private val full = HashMap<String, Long>()
        private var cancelled = 0L
        private val served = HashMap<String, MutableSet<String>>()
        var resumed = 0
            private set
        var yielded = 0
            private set
        var cutOff = 0
            private set
        private var switches = 0
        private var switching = false
        private val rows = MovingSeriesFake(
            StoredSeriesFake(listOf(StoredSeries(Series(id, "Anime"))), entries.mapIndexed { order, address -> stored(address, order) }),
            pause = { delay(random.nextLong(3 * SETTLE_MS)) },
        )
        private var instance = Instance()

        private inner class Instance {
            val dispatcher = Freezable(StandardTestDispatcher(scope.testScheduler))
            val gates = mutableListOf<Gate>()
            val ops = mutableListOf<Triple<Job, () -> Unit, String>>()
            val drains = HashMap<Boolean, Job>()
            var free = Long.MAX_VALUE
            private var resolutions = 0
            val store = OfflineMediaStore(File(root, "store"), dispatcher)
            val transport = object : FakeSeriesTransport() {
                override suspend fun file(
                    url: String,
                    headers: Map<String, String>,
                    into: File,
                    range: LongRange?,
                    resume: Resume?,
                    onOpen: suspend (Opened) -> Unit,
                    onBytes: suspend (done: Long, total: Long?) -> Unit,
                ): FetchedFile {
                    val body = body(url)
                    val total = body.size.toLong()
                    val start = resume?.takeIf { it.validator == version(url) }?.offset ?: 0L
                    if (start > 0L) resumed++
                    onOpen(Opened(url, version(url), total, start))
                    onBytes(start, total)
                    if (start > 0L) into.writeBytes(into.readBytes().copyOf(start.toInt()))
                    val half = (start.toInt() + body.size) / 2
                    append(into, body.copyOfRange(start.toInt(), half))
                    val gate = Gate(entryOf(url)).also { gates += it }
                    val answer = withContext(NonCancellable) { gate.reply.await() }
                    gates -= gate
                    when (answer) {
                        Answer.COMPLETE -> append(into, body.copyOfRange(half, body.size))
                        Answer.TRANSIENT -> throw TransitFailed(IOException("Connection reset"))
                        Answer.EXPIRED -> throw HttpStatusException(403, url)
                        Answer.DISK_FULL -> {
                            free = 0L
                            throw IOException("No space left on device")
                        }
                    }
                    return FetchedFile(url)
                }

                override fun freeBytes(): Long = free.also { free = Long.MAX_VALUE }
            }
            val downloads = SeriesDownloads(
                store = store,
                queueFile = File(root, "queue.json"),
                repository = rows,
                source = { key -> MediaSource(key) { entry -> EntryMedia.Streams(listOf(MediaStream(nextUrl(entry), "1080p"))) } },
                covers = { null },
                transport = transport,
                scheduler = object : DownloadScheduler {
                    override suspend fun schedule(automatic: Boolean) = Unit
                    override suspend fun ensureScheduled(automatic: Boolean) = Unit
                },
                deleteAfterReading = { false },
                files = AtomicJsonFileStore(dispatcher),
                retryDelay = 1.milliseconds,
            )

            fun launch(name: String, onDone: () -> Unit = {}, block: suspend () -> Unit) {
                val job = scope.backgroundScope.launch(dispatcher) { block() }
                ops += Triple(job, onDone, name)
                trace += name
            }

            fun idle() = gates.isEmpty() && ops.all { it.first.isCompleted } && drains.values.all { it.isCompleted }

            fun draining(automatic: Boolean) = drains[automatic]?.isActive == true

            fun drain(automatic: Boolean, name: String) {
                if (draining(automatic)) return
                drains[automatic] = scope.backgroundScope.launch(dispatcher) { downloads.drain(automatic) }
                trace += name
            }

            fun nextUrl(entry: SeriesEntry) = "https://video.test${entry.address}/${random.nextInt(MIRRORS)}.mp4?v=${random.nextInt(VERSIONS)}&t=${resolutions++}".also { served.getOrPut(entry.address) { HashSet() } += it }
        }

        suspend fun run() {
            repeat(STEPS) { step(); settle(); check() }
            finish()
        }

        private fun step() {
            val roll = random.nextInt(100)
            val entry = entries.random(random)
            val live = instance
            if (switching && live.idle()) {
                switching = false
                rows.gone.clear()
                trace += "series stored again"
            }
            when {
                roll < 23 && switching -> Unit
                roll < 3 -> switchSource(live)
                roll < 23 -> {
                    val start = ++clock
                    val automatic = random.nextBoolean()
                    live.launch("enqueue $entry, automatic $automatic", onDone = { enqueued[entry] = maxOf(enqueued[entry] ?: 0L, start) }) {
                        live.downloads.download(id, listOf(entry), automatic)
                    }
                }
                roll < 30 -> {
                    val at = ++clock
                    deleted[entry] = at
                    live.launch("delete $entry", onDone = { removed[entry] = maxOf(removed[entry] ?: 0L, at) }) { live.downloads.delete(id, entry) }
                }
                roll < 33 -> {
                    val at = ++clock
                    entries.forEach { deleted[it] = at }
                    live.launch("delete series", onDone = { entries.forEach { removed[it] = maxOf(removed[it] ?: 0L, at) } }) { live.downloads.deleteSeries(id) }
                }
                roll < 35 -> {
                    cancelled = ++clock
                    live.launch("cancel all") { live.downloads.cancelAll() }
                }
                roll < 40 -> live.drain(automatic = false, "drain")
                roll < 46 -> live.drain(automatic = true, "automatic drain")
                roll < 51 -> random.nextBoolean().let { lane -> if (live.draining(lane)) { live.drains.getValue(lane).cancel(); trace += "stop drain, automatic $lane" } }
                roll < 57 -> if (live.draining(automatic = true) && !live.draining(automatic = false) && live.gates.isNotEmpty()) {
                    live.drain(automatic = false, "yield")
                    yielded++
                }
                roll < 97 -> live.gates.randomOrNull(random)?.let { gate ->
                    val answer = when (random.nextInt(100)) {
                        in 0 until 60 -> Answer.COMPLETE
                        in 60 until 75 -> Answer.TRANSIENT
                        in 75 until 90 -> Answer.EXPIRED
                        else -> Answer.DISK_FULL
                    }
                    if (answer == Answer.DISK_FULL) full[gate.entry] = ++clock
                    trace += "${gate.entry} answers $answer"
                    gate.reply.complete(answer)
                }
                else -> die()
            }
        }

        private fun switchSource(live: Instance) {
            val at = ++clock
            entries.forEach { deleted[it] = at }
            switching = true
            val to = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_${seed * 1000 + switches++}"), "/switched"), "Anime")
            live.launch("switch source", onDone = { entries.forEach { removed[it] = maxOf(removed[it] ?: 0L, at) } }) {
                with(live.downloads) { rows.switchSource(id, MediaSource(to.id.source) { error("unused") }, to, ::promiseRemoval, ::withdrawRemoval, ::deleteSeries) }
            }
        }

        private fun die() {
            trace += "process death"
            if (rows.gone.isNotEmpty() && promises().isNotEmpty()) cutOff++
            val at = ++clock
            if (instance.ops.any { it.first.isActive }) entries.forEach { uncertain[it] = at }
            instance.dispatcher.frozen = true
            instance = Instance().also { live -> live.launch("resume") { live.downloads.resume() } }
        }

        private fun settle() {
            scope.advanceTimeBy(SETTLE_MS)
            scope.runCurrent()
            instance.ops.removeAll { (job, done) -> job.isCompleted.also { if (it && !job.isCancelled) done() } }
        }

        private suspend fun check() {
            val live = instance
            fail(live.gates.size <= 1, "both lanes fetch at once: ${live.gates.map { it.entry }}")
            val onDevice = live.downloads.downloaded(id)
            onDevice.forEach { entry ->
                val removedBefore = (removed[entry] ?: 0L) > maxOf(enqueued[entry] ?: 0L, uncertain[entry] ?: 0L)
                fail(!removedBefore, "$entry was committed after its removal returned")
                val bytes = File(checkNotNull(checkNotNull(live.downloads.chapter(id, entry)).media.first().localPath)).readBytes()
                fail(served[entry].orEmpty().any { body(it).contentEquals(bytes) }, "$entry holds bytes from more than one stream or attempt")
            }
            val queued = live.downloads.states(id).first().filterValues { it is ChapterDownload.Queued }.keys
            val onFile = queueFile()
            fail(onFile.size == onFile.toSet().size, "the queue file holds a duplicate: $onFile")
            fail(onFile.toSet() == queued, "the queue file $onFile differs from memory $queued")
            entries.forEach { entry ->
                val wanted = (enqueued[entry] ?: 0L) > maxOf(deleted[entry] ?: 0L, cancelled, full[entry] ?: 0L, uncertain[entry] ?: 0L)
                fail(!wanted || entry in onDevice || entry in queued, "a live request for $entry was dropped")
            }
            if (!live.idle()) return
            fail(strayStaging(queued).isEmpty(), "staging without a queued entry remains while the store is idle: ${strayStaging(queued)}")
            fail(promises().isEmpty(), "a removal is still promised while the store is idle: ${promises()}")
            fail(rows.gone.isEmpty() || onDevice.isEmpty(), "$onDevice stayed on the device after its series was switched away")
        }

        private suspend fun finish() {
            repeat(FINISH_ROUNDS) {
                if (instance.idle()) return@repeat
                instance.gates.toList().forEach { it.reply.complete(Answer.COMPLETE) }
                settle()
            }
            fail(instance.idle(), "the store never became idle: gates=${instance.gates.map { it.entry }} ops=${instance.ops.filter { it.first.isActive }.map { it.third }} drains=${instance.drains.mapValues { it.value.isActive }}")
            check()
            instance.dispatcher.frozen = true
            instance = Instance()
            instance.downloads.resume()
            instance.downloads.downloaded(id)
            val stray = strayStaging(queueFile().toSet())
            fail(stray.isEmpty(), "staging without a queued entry survived a restart: $stray")
        }

        private fun strayStaging(queued: Set<String>) = File(root, "store").listFiles().orEmpty().filter { it.name.startsWith(".") }.filter { staged ->
            val record = File(staged, "partial.json").takeIf { it.isFile } ?: return@filter true
            Json.parseToJsonElement(record.readText()).jsonObject.getValue("post").jsonPrimitive.content !in queued
        }

        private fun promises(): List<String> {
            val file = File(root, "series_download_removals.json").takeIf { it.isFile } ?: return emptyList()
            return Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonPrimitive.content }
        }

        private fun queueFile(): List<String> {
            val file = File(root, "queue.json").takeIf { it.isFile } ?: return emptyList()
            return Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject.getValue("entry").jsonPrimitive.content }
        }

        private fun fail(holds: Boolean, message: String) {
            if (!holds) throw AssertionError("seed $seed: $message\n" + trace.takeLast(TRACE_TAIL).joinToString("\n"))
        }
    }

    private fun stored(address: String, order: Int) = StoredSeriesEntry(SeriesEntry(address, address), sourceOrder = order, firstSeenAtEpochMs = 0L)

    private fun entryOf(url: String) = url.removePrefix("https://video.test").substringBeforeLast('/')

    private fun version(url: String) = url.substringBefore("&t=")

    private fun body(url: String): ByteArray = FakeSeriesTransport.MP4 + ByteArray(BODY_BYTES) { offset -> (version(url).hashCode() * 31 + offset).toByte() }

    private fun append(file: File, bytes: ByteArray) = FileOutputStream(file, true).use { it.write(bytes) }

    private companion object {
        const val ENTRIES = 3
        const val MIRRORS = 2
        const val VERSIONS = 2
        const val STEPS = 200
        const val BODY_BYTES = 512
        const val SETTLE_MS = 5L
        const val FINISH_ROUNDS = 400
        const val TRACE_TAIL = 40
        val SEEDS = (1..40).toList()
    }
}
