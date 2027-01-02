package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.playable
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.title
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer

sealed interface ChapterDownload {
    data class Queued(val progress: Float?) : ChapterDownload

    data object OnDevice : ChapterDownload
}

data class QueuedChapter(
    val series: SeriesId,
    val entry: String,
    val automatic: Boolean = false,
    val attempts: Int = 0,
    val heldSinceEpochMs: Long? = null,
) {
    internal fun postId() = PostId(series.source, entry)

    internal fun asksFor(other: QueuedChapter) = series == other.series && entry == other.entry

    internal fun heldAgain(nowEpochMs: Long) = copy(attempts = attempts + 1, heldSinceEpochMs = heldSinceEpochMs ?: nowEpochMs)

    internal fun spentAt(nowEpochMs: Long) =
        attempts >= MAX_HOLDS && heldSinceEpochMs != null && nowEpochMs - heldSinceEpochMs >= MAX_HELD.inWholeMilliseconds
}

private const val MAX_HOLDS = 5
private val MAX_HELD = 3.days

data class DrainProgress(val series: String, val chapter: String, val seriesId: SeriesId, val number: Int, val of: Int, val fraction: Float?)

data class ChapterName(val seriesId: SeriesId, val series: String, val chapter: String)

data class DrainResult(
    val downloaded: Int,
    val failed: List<ChapterName> = emptyList(),
    val retry: Boolean = false,
    val noSpace: Boolean = false,
    val stopped: Exception? = null,
)

class ChapterUnavailable(message: String) : IOException(message)

enum class DownloadChoice {
    NEXT_UNREAD,
    ALL_UNREAD,
    ALL,
}

interface DownloadScheduler {
    suspend fun schedule(automatic: Boolean)

    suspend fun ensureScheduled(automatic: Boolean)
}

fun seriesOfflineOwner(id: SeriesId): String = "$SERIES_OWNER_PREFIX${id.source.id}\n${id.address}"

fun seriesIdOfOfflineOwner(owner: String): SeriesId? {
    val pieces = owner.takeIf { it.startsWith(SERIES_OWNER_PREFIX) }?.removePrefix(SERIES_OWNER_PREFIX)?.split('\n', limit = 2)
    if (pieces == null || pieces.size != 2 || pieces[1].isEmpty()) return null
    return SourceKey.parse(pieces[0])?.let { SeriesId(it, pieces[1]) }
}

private const val SERIES_OWNER_PREFIX = "series:"

fun chapterPost(series: Series, entry: SeriesEntry, cover: String?, pages: List<ImageRef> = emptyList()) =
    entryPost(series, entry, cover, pages, mediaCount = pages.size.takeIf { it > 0 })

fun episodePost(series: Series, entry: SeriesEntry, cover: String?, streams: List<MediaStream> = emptyList()): Post {
    val playable = streams.playable()
    val video = playable.takeIf { it.isNotEmpty() }?.let { ImageRef(url = null, localPath = null, mime = null, streams = it) }
    return entryPost(series, entry, cover, listOfNotNull(video), mediaCount = 1)
}

internal fun downloadedEpisodePost(series: Series, entry: SeriesEntry, cover: String?, media: List<ImageRef>) =
    entryPost(series, entry, cover, media, mediaCount = media.size)

private fun entryPost(series: Series, entry: SeriesEntry, cover: String?, media: List<ImageRef>, mediaCount: Int?) = Post(
    id = PostId(series.id.source, entry.address),
    preview = ImageRef(url = cover, localPath = null, mime = null),
    full = media.firstOrNull(),
    pageUrl = null,
    width = null,
    height = null,
    canonicalTags = emptyList(),
    rawTags = emptyList(),
    authorName = null,
    createdAtEpochMs = entry.uploadedAtEpochMs,
    title = "${series.title} · ${entry.title}",
    media = media,
    mediaCount = mediaCount,
    galleryLengthUnknown = media.isEmpty(),
)

class SeriesDownloads(
    private val store: OfflineMediaStore,
    private val queueFile: File,
    private val repository: SeriesRepository,
    private val source: suspend (SourceKey) -> SeriesSource?,
    private val covers: SeriesCovers,
    private val transport: SeriesTransport,
    private val scheduler: DownloadScheduler,
    private val deleteAfterReading: suspend () -> Boolean,
    private val downloadQuality: suspend () -> VideoQuality = { VideoQuality.BEST },
    private val metered: () -> Boolean = { false },
    private val files: AtomicJsonFileStore = AtomicJsonFileStore(),
    private val retryDelay: Duration = 2.seconds,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val promisesFile = queueFile.resolveSibling("series_download_removals.json")
    private val lock = Mutex()
    private val removals = Mutex()
    private val episodes = EpisodeDownloads(store, transport, retryDelay)

    private val drains = Mutex()
    private val queue = MutableStateFlow<List<QueuedChapter>>(emptyList())
    private val fetching = MutableStateFlow<Pair<QueuedChapter, Float?>?>(null)
    private val finished = MutableStateFlow<List<QueuedChapter>>(emptyList())
    private val passedOver = MutableStateFlow<Map<Boolean, Set<SourceKey>>>(emptyMap())
    private var loaded = false

    private val draining = mutableMapOf<Boolean, Any>()
    private var active: Fetch? = null

    private var sourceChanges = 0

    fun states(id: SeriesId): Flow<Map<String, ChapterDownload>> = flow {
        lock.withLock { load() }
        emitAll(
            combine(onDevice(id), queue, fetching) { downloaded, queued, current ->
                queued.filter { it.series == id }.associate<QueuedChapter, String, ChapterDownload> { chapter ->
                    chapter.entry to ChapterDownload.Queued(current?.takeIf { it.first.asksFor(chapter) }?.second)
                } + downloaded.associateWith { ChapterDownload.OnDevice }
            },
        )
    }

    internal fun queued(): Flow<QueueSnapshot> = flow {
        lock.withLock { load() }
        emitAll(combine(queue, fetching, finished, passedOver, ::QueueSnapshot))
    }

    suspend fun chapter(id: SeriesId, entry: String): Post? = store.find(PostId(id.source, entry))
        ?: currentAddresses(id, store.load().chapters(id)).entries.firstOrNull { it.value == entry }?.let { store.find(PostId(id.source, it.key)) }

    fun leadPages(id: SeriesId): Flow<Map<String, List<ImageRef>>> = onEntryChanges(id, store.scannedSnapshots.map { it.leadPages(id) }) { pages, listed ->
        val current = currentAddresses(id, pages.keys, listed)
        pages.mapKeys { (saved, _) -> current.getValue(saved) }
    }

    suspend fun downloaded(id: SeriesId): Set<String> = currentAddresses(id, store.load().chapters(id)).values.toSet()

    fun onDevice(id: SeriesId): Flow<Set<String>> = onEntryChanges(id, store.scannedSnapshots.map { it.chapters(id) }) { saved, listed ->
        currentAddresses(id, saved, listed).values.toSet()
    }

    private fun <T> onEntryChanges(id: SeriesId, saved: Flow<T>, resolve: suspend (T, Set<String>) -> T): Flow<T> = combine(
        saved.distinctUntilChanged(),
        repository.observeEntries(id).map { rows -> rows.mapTo(HashSet()) { it.entry.address } }.distinctUntilChanged().onStart { emit(HashSet()) },
        resolve,
    ).distinctUntilChanged()

    private suspend fun currentAddresses(id: SeriesId, saved: Set<String>, listed: Set<String> = emptySet()): Map<String, String> {
        if (listed.containsAll(saved)) return saved.associateWith { it }
        val holders = repository.storedEntries(id).progressHolders()
        return saved.associateWith { holders[it]?.entry?.address ?: it }
    }

    fun downloadedCounts(): Flow<Map<SeriesId, Int>> = store.scannedSnapshots.map { snapshot ->
        snapshot.postsByOwner.mapNotNull { (owner, posts) -> seriesIdOfOfflineOwner(owner)?.takeIf { posts.isNotEmpty() }?.let { it to posts.size } }.toMap()
    }.distinctUntilChanged()

    suspend fun resume() {
        keepRemovalPromises()
        val queued = lock.withLock {
            load()
            queue.value
        }
        store.keepPartials(queued.mapTo(HashSet(), QueuedChapter::postId))
        deleteRead()
        queued.map { it.automatic }.distinct().forEach { scheduler.ensureScheduled(it) }
    }

    suspend fun rescheduleOnChanges(sources: Flow<*>, network: Flow<*>): Unit = coroutineScope {
        launch {
            sources.distinctUntilChanged().drop(1).collect {
                lock.withLock { sourceChanges++ }
                reschedule(automatic = false, evenDraining = false)
                reschedule(automatic = true, evenDraining = false)
            }
        }
        launch { network.distinctUntilChanged().drop(1).collect { reschedule(automatic = false, evenDraining = true) } }
    }

    private suspend fun reschedule(automatic: Boolean, evenDraining: Boolean) {
        val schedule = lock.withLock {
            load()
            val idle = isIdle(automatic)
            queue.value.any { it.automatic == automatic } && (evenDraining || idle)
        }
        if (schedule) scheduler.schedule(automatic)
    }

    private fun isIdle(automatic: Boolean): Boolean {
        if (automatic in draining) return false
        passedOver.value -= automatic
        return true
    }

    suspend fun deleteRead(noReaderOpen: () -> Boolean = { true }) {
        if (!deleteAfterReading()) return
        store.load().postsByOwner.forEach { (owner, posts) ->
            val id = seriesIdOfOfflineOwner(owner) ?: return@forEach
            val chapters = currentAddresses(id, posts.mapTo(HashSet()) { it.sourcePostId }).values
            val series = repository.series(id) ?: return@forEach
            val read = repository.entries(id).readingChapters(series).filter { it.done }.flatMapTo(HashSet()) { it.addresses }
            (chapters intersect read).minus(setOfNotNull(series.lastOpenedEntry)).forEach {
                if (!noReaderOpen()) return
                delete(id, it)
            }
        }
    }

    suspend fun download(id: SeriesId, entries: List<String>, automatic: Boolean = false) = enqueue(id, automatic) { _, _ -> entries }

    suspend fun download(id: SeriesId, choice: DownloadChoice, within: Set<String>? = null) {
        val series = repository.series(id) ?: return
        val all = repository.entries(id)
        val entries = all.filter { within == null || it.entry.address in within }
        enqueue(id, automatic = false) { present, waiting ->
            chaptersToDownload(choice, series, entries, present, continueEntry(series, all, present)?.entry?.address, waiting)
        }
    }

    private suspend fun enqueue(
        id: SeriesId,
        automatic: Boolean,
        pick: (present: Set<String>, waiting: Set<String>) -> List<String>,
    ): Unit = withContext(NonCancellable) {
        val schedule = removals.withLock {
            lock.withLock {
                load()
                val (waiting, queued) = queue.value.filter { it.series == id }.partition { it.automatic && !automatic }
                val present = downloaded(id) + queued.map { it.entry }
                val added = pick(present, waiting.mapTo(HashSet()) { it.entry }).distinct().filter { it !in present }.map { QueuedChapter(id, it, automatic) }
                if (added.isEmpty()) return@withContext
                save(queue.value.filterNot { queued -> added.any(queued::asksFor) } + added)
                active?.takeIf { fetch -> waiting.any { it === fetch.chapter } }?.let { fetch ->
                    fetch.chapter = added.firstOrNull(fetch.chapter::asksFor) ?: fetch.chapter
                }
                isIdle(automatic)
            }
        }
        if (schedule) scheduler.schedule(automatic)
    }

    suspend fun downloadNew(update: SeriesUpdate) {
        runCatchingExceptionsPreservingCancellation {
            val series = repository.series(update.series.id) ?: return
            if (!series.followed || !series.downloadNewChapters) return
            download(update.series.id, update.newEntries.asReversed().map { it.address }, automatic = true)
        }.onFailure { error ->
            Diagnostics.report("series", "New chapters could not be queued for download", error)
        }
    }

    fun waitingByLane(sourcesChanged: Flow<*>): Flow<Map<Boolean, List<QueuedChapter>>> = flow {
        lock.withLock { load() }
        emitAll(
            combine(queue, sourcesChanged.map { }.onStart { emit(Unit) }) { queued, _ ->
                val off = queued.mapTo(HashSet()) { it.series.source }.filterTo(HashSet()) { isOff(it) }
                queued.filter { it.series.source in off }.groupBy { it.automatic }
            }.distinctUntilChanged(),
        )
    }

    private suspend fun isOff(key: SourceKey): Boolean =
        runCatchingExceptionsPreservingCancellation { source(key) == null }.getOrDefault(false)

    suspend fun delete(id: SeriesId, entry: String) = delete(id, setOf(entry))

    suspend fun delete(id: SeriesId, entries: Set<String>) = withContext(NonCancellable) {
        removals.withLock {
            discard { it.series == id && it.entry in entries }
            val saved = currentAddresses(id, store.load().chapters(id)).filter { (address, current) -> address in entries || current in entries }
            store.removeOwner(seriesOfflineOwner(id), saved.keys.mapTo(HashSet()) { PostId(id.source, it) })
        }
    }

    suspend fun deleteSeries(id: SeriesId) = withContext(NonCancellable) {
        removals.withLock {
            discard { it.series == id }
            store.removeOwner(seriesOfflineOwner(id))
            clearPromise(id)
        }
    }

    suspend fun promiseRemoval(id: SeriesId) = removals.withLock {
        files.write(promisesFile, promises() + seriesOfflineOwner(id), PROMISES_SERIALIZER)
    }

    suspend fun withdrawRemoval(id: SeriesId) = withContext(NonCancellable) { removals.withLock { clearPromise(id) } }

    private suspend fun keepRemovalPromises() {
        runCatchingExceptionsPreservingCancellation {
            removals.withLock { promises() }.mapNotNull(::seriesIdOfOfflineOwner).forEach { id ->
                if (repository.series(id) == null) deleteSeries(id) else withdrawRemoval(id)
            }
        }.onFailure { error ->
            Diagnostics.report("series", "Downloads left by a source switch could not be removed", error)
        }
    }

    private suspend fun clearPromise(id: SeriesId) {
        val promised = promises()
        val owner = seriesOfflineOwner(id)
        if (owner in promised) files.write(promisesFile, promised - owner, PROMISES_SERIALIZER)
    }

    private suspend fun promises(): Set<String> = files.read(promisesFile, emptySet(), PROMISES_SERIALIZER)

    suspend fun cancel(id: SeriesId, entry: String) = withContext(NonCancellable) { discard { it.series == id && it.entry == entry } }

    suspend fun cancelAll() = withContext(NonCancellable) { discard { true } }

    suspend fun drain(automatic: Boolean, onProgress: suspend (DrainProgress) -> Unit = {}): DrainResult {
        val token = Any()
        val held = lock.withLock {
            load()
            draining[automatic] = token
            Held(sourceChanges)
        }
        var downloaded = 0
        val failed = mutableListOf<ChapterName>()
        var noSpace = false
        var yielded = false
        var stopped: Exception? = null
        try {
            while (!yielded) {
                yielded = !takesTurn(automatic)
                if (yielded) break
                val (chapter, outcome) = drains.withLock { fetchNext(automatic, token, held, downloaded + failed.size + 1, onProgress) } ?: break
                val source = chapter.seriesId.source
                when (outcome) {
                    Outcome.DOWNLOADED -> downloaded++
                    Outcome.UNAVAILABLE -> failed += chapter
                    Outcome.NO_SPACE -> {
                        failed += chapter
                        noSpace = true
                    }
                    Outcome.SOURCE_OFF -> {
                        held.sources += source
                        held.off += source
                    }
                    Outcome.LATER -> held.sources += source
                    Outcome.YIELDED -> yielded = true
                    Outcome.REMOVED -> Unit
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            stopped = error
        } finally {
            withContext(NonCancellable) {
                lock.withLock { if (draining.remove(automatic, token)) passedOver.value -= automatic }
                if (!automatic) reschedule(automatic = true, evenDraining = false)
            }
        }
        return DrainResult(downloaded, failed, retry = yielded || (held.sources - held.off).isNotEmpty(), noSpace = noSpace, stopped = stopped)
    }

    private suspend fun takesTurn(automatic: Boolean): Boolean = lock.withLock {
        if (!automatic) active?.takeIf { it.automatic }?.yieldTurn()
        !automatic || false !in draining
    }

    private suspend fun fetchNext(
        automatic: Boolean,
        token: Any,
        held: Held,
        number: Int,
        onProgress: suspend (DrainProgress) -> Unit,
    ): Pair<ChapterName, Outcome>? {
        val (next, remaining) = lock.withLock {
            if (held.changes != sourceChanges) held.releaseOff(sourceChanges)
            passedOver.value += automatic to held.sources - held.off
            val lane = queue.value.filter { it.automatic == automatic && it.series.source !in held.sources }
            if (lane.isEmpty()) draining.remove(automatic, token)
            lane.firstOrNull() to lane.size
        }
        next ?: return null
        val name = names(next)
        val outcome = fetchQueued(next) { fraction ->
            onProgress(DrainProgress(name.series, name.chapter, next.series, number, number + remaining - 1, fraction))
        }
        return name to outcome
    }

    private suspend fun fetchQueued(chapter: QueuedChapter, onProgress: suspend (Float?) -> Unit): Outcome = coroutineScope {
        var outcome = Outcome.REMOVED
        val job = launch(start = CoroutineStart.LAZY) { outcome = fetched(chapter, onProgress) }
        val fetch = Fetch(chapter, job)
        register(fetch)
        job.start()
        try {
            job.join()
        } finally {
            withContext(NonCancellable) {
                job.cancelAndJoin()
                outcome = settled(fetch, outcome)
                if (outcome.leavesQueue) store.discardPartials(chapter.postId())
            }
        }
        outcome
    }

    private suspend fun settled(fetch: Fetch, ended: Outcome): Outcome = lock.withLock {
        if (ended == Outcome.DOWNLOADED) finished.value += fetch.chapter
        active = null
        fetching.value = null
        val outcome = when {
            ended == Outcome.REMOVED && fetch.yielded -> Outcome.YIELDED
            ended == Outcome.LATER -> held(fetch.chapter)
            else -> ended
        }
        if (outcome.leavesQueue) save(queue.value.filterNot { it === fetch.chapter })
        outcome
    }

    private suspend fun held(chapter: QueuedChapter): Outcome {
        val now = clock()
        val held = chapter.heldAgain(now)
        if (held.spentAt(now)) return Outcome.UNAVAILABLE
        save(queue.value.filterNot { it === chapter } + held)
        return Outcome.LATER
    }

    private suspend fun register(fetch: Fetch) = lock.withLock {
        when {
            queue.value.none { it === fetch.chapter } -> fetch.job.cancel()
            fetch.automatic && false in draining -> fetch.yieldTurn()
            else -> active = fetch
        }
    }

    private suspend fun fetched(chapter: QueuedChapter, onProgress: suspend (Float?) -> Unit): Outcome = try {
        fetchChapter(chapter, onProgress)
        Outcome.DOWNLOADED
    } catch (error: CancellationException) {
        throw error
    } catch (_: ChapterUnavailable) {
        Outcome.UNAVAILABLE
    } catch (_: NoSpaceLeft) {
        Outcome.NO_SPACE
    } catch (_: SourceOff) {
        Outcome.SOURCE_OFF
    } catch (_: Exception) {
        Outcome.LATER
    }

    private suspend fun fetchChapter(chapter: QueuedChapter, onProgress: suspend (Float?) -> Unit) {
        val series = repository.series(chapter.series)?.series ?: throw ChapterUnavailable("The series is not stored")
        val entry = repository.listedEntry(chapter.series, chapter.entry)?.entry?.takeIf { it.address == chapter.entry }
            ?: throw ChapterUnavailable("The source no longer lists this chapter")
        val owner = seriesOfflineOwner(chapter.series)
        if (removals.withLock { store.retain(PostId(chapter.series.source, entry.address), owner) } != null) return
        val source = this.source(chapter.series.source) ?: throw SourceOff()
        val cover = covers.address(series)
        val progress: suspend (Float?) -> Unit = { fraction ->
            fetching.value = chapter to fraction
            onProgress(fraction)
        }
        val pages = when (val media = attempts { requireSpace(transport); source.media(entry) }) {
            is EntryMedia.Pages -> media.pages
            is EntryMedia.Streams -> return episodes.save(
                EpisodeDownloads.Request(
                    owner = owner,
                    post = { downloadedEpisodePost(series, entry, cover, it) },
                    quality = downloadQuality(),
                    metered = metered(),
                    resolve = {
                        when (val again = attempts { requireSpace(transport); source.media(entry) }) {
                            is EntryMedia.Streams -> again.streams
                            is EntryMedia.Pages -> throw ChapterUnavailable("The entry is no longer an episode")
                        }
                    },
                    onProgress = progress,
                ),
                media.streams,
            )
        }.ifEmpty { throw ChapterUnavailable("The chapter has no pages") }
        if (pages.any { it.url == null }) throw ChapterUnavailable("A page has no address")
        progress(0f)
        val done = AtomicInteger()
        val post = chapterPost(series, entry, cover, pages)
        spaceChecked(transport) {
            store.save(post, pages, owner, parallel = PARALLEL_PAGES) { page, file ->
                val type = attempts { spaceChecked(transport) { transport.page(checkNotNull(page.url), file) } }
                progress(done.incrementAndGet().toFloat() / pages.size)
                type
            }
        }
    }

    private suspend fun <T> attempts(block: suspend () -> T): T = downloadAttempts(retryDelay, { it !is NoSpaceLeft && it !is ChapterUnavailable && !it.waitsOutRateLimit() }, block)

    private suspend fun names(chapter: QueuedChapter): ChapterName {
        val series = repository.series(chapter.series)?.series?.title.orEmpty()
        val name = repository.storedEntry(chapter.series, chapter.entry)?.entry?.title.orEmpty()
        return ChapterName(chapter.series, series, name)
    }

    private suspend fun discard(matches: (QueuedChapter) -> Boolean) {
        val (removed, job) = lock.withLock {
            load()
            val removed = queue.value.filter(matches)
            if (removed.isNotEmpty()) save(queue.value.filterNot(matches))
            removed to active?.takeIf { matches(it.chapter) }?.job
        }
        job?.cancelAndJoin()
        removed.forEach { store.discardPartials(it.postId()) }
    }

    private suspend fun load() {
        if (loaded) return
        queue.value = files.read(queueFile, emptyList(), QUEUE_SERIALIZER).mapNotNull(QueuedChapterRecord::toDomain)
        loaded = true
    }

    private suspend fun save(chapters: List<QueuedChapter>) {
        files.write(queueFile, chapters.map(QueuedChapterRecord::fromDomain), QUEUE_SERIALIZER)
        if (queue.value.isEmpty()) finished.value = emptyList()
        queue.value = chapters
    }

    private fun OfflineMediaSnapshot.chapters(id: SeriesId): Set<String> =
        postsByOwner[seriesOfflineOwner(id)].orEmpty().mapTo(HashSet()) { it.sourcePostId }

    private fun OfflineMediaSnapshot.leadPages(id: SeriesId): Map<String, List<ImageRef>> =
        postsByOwner[seriesOfflineOwner(id)].orEmpty().mapNotNull { post -> leadPages[post]?.let { post.sourcePostId to it } }.toMap()

    companion object {
        const val NEXT_UNREAD_COUNT = 5
        private const val PARALLEL_PAGES = 3
        private val QUEUE_SERIALIZER = ListSerializer(serializer<QueuedChapterRecord>())
        private val PROMISES_SERIALIZER = SetSerializer(String.serializer())
    }
}

private enum class Outcome(val leavesQueue: Boolean) {
    DOWNLOADED(true),
    UNAVAILABLE(true),
    NO_SPACE(true),
    SOURCE_OFF(false),
    LATER(false),
    YIELDED(false),
    REMOVED(false),
}

private class Fetch(var chapter: QueuedChapter, val job: Job) {
    val automatic = chapter.automatic
    var yielded = false
        private set

    fun yieldTurn() {
        yielded = true
        job.cancel()
    }
}

private class Held(var changes: Int) {
    val sources = HashSet<SourceKey>()
    val off = HashSet<SourceKey>()

    fun releaseOff(changes: Int) {
        this.changes = changes
        sources -= off
        off.clear()
    }
}

private class SourceOff : IOException("The series' source is not on")

fun chaptersToDownload(
    choice: DownloadChoice,
    series: StoredSeries,
    entries: List<StoredSeriesEntry>,
    present: Set<String>,
    continuing: String?,
    waiting: Set<String> = emptySet(),
): List<String> {
    val ordered = entries.readingChapters(series, present = present)
    val missing = { chapter: ReadingChapter -> chapter.addresses.none(present::contains) }
    val picked = when (choice) {
        DownloadChoice.ALL -> ordered
        DownloadChoice.ALL_UNREAD -> ordered.filter { !it.done }
        DownloadChoice.NEXT_UNREAD -> {
            val from = continuing?.let { next -> ordered.indexOfFirst { next in it.addresses } }?.coerceAtLeast(0) ?: 0
            ordered.drop(from).filter { !it.done && missing(it) }.take(SeriesDownloads.NEXT_UNREAD_COUNT)
        }
    }
    return picked.filter(missing).map { chapter -> chapter.addresses.firstOrNull(waiting::contains) ?: chapter.entry.entry.address }
}

@Serializable
private data class QueuedChapterRecord(
    @SerialName("source") val source: String,
    @SerialName("series") val series: String,
    @SerialName("entry") val entry: String,
    @SerialName("automatic") val automatic: Boolean = false,
    @SerialName("attempts") val attempts: Int = 0,
    @SerialName("heldSinceEpochMs") val heldSinceEpochMs: Long? = null,
) {
    fun toDomain() = SourceKey.parse(source)?.let { QueuedChapter(SeriesId(it, series), entry, automatic, attempts, heldSinceEpochMs) }

    companion object {
        fun fromDomain(chapter: QueuedChapter) = QueuedChapterRecord(
            chapter.series.source.id, chapter.series.address, chapter.entry, chapter.automatic, chapter.attempts, chapter.heldSinceEpochMs,
        )
    }
}
