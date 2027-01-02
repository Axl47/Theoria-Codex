package com.theoriacodex.app.series

import com.theoriacodex.app.di.SeriesDependencies
import com.theoriacodex.app.viewer.ViewerChapter
import com.theoriacodex.app.viewer.ViewerPageFraction
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.ViewerPlaybackProgress
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.ViewerStripMark
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.chapterPost
import com.theoriacodex.data.repository.episodePost
import com.theoriacodex.data.repository.offlineEntryMedia
import com.theoriacodex.data.repository.readingChapters
import com.theoriacodex.data.repository.resumePageIndex
import com.theoriacodex.data.repository.resumePageOffset
import com.theoriacodex.data.repository.resumePositionMs
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.missingChapters
import com.theoriacodex.domain.series.numberedByVolume
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.seriesReadingMode
import com.theoriacodex.domain.series.title
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class SeriesReader(private val series: SeriesDependencies) {
    private val open = AtomicInteger()
    private val progressWrites = Mutex()

    suspend fun session(
        id: SeriesId,
        entryAddress: String,
        pageIndex: Int? = null,
        sessionId: String? = null,
        startPositionMs: Long? = null,
        peekIfStarted: Boolean = false,
        forcePeek: Boolean = false,
    ): ViewerSession? = withContext(Dispatchers.Default) {
        val stored = series.repository.series(id) ?: return@withContext null
        val listed = series.repository.entries(id)
        val opened = series.repository.listedEntry(id, entryAddress)?.entry?.address ?: return@withContext null
        val entries = listed.readingChapters(stored, anchor = opened, present = series.downloads.downloaded(id)).map { it.entry }
        val start = entries.indexOfFirst { it.entry.address == opened }.takeIf { it >= 0 } ?: return@withContext null
        val explicitStart = sessionId == null || forcePeek
        val trackProgress = !forcePeek && !(peekIfStarted && series.repository.hasAnyProgress(id))
        val context = ViewerLaunchContext(seriesQueryHash(id, trackProgress), start, ViewerStreamSource.SERIES, scrollOffsetHint = 0)
        fun postId(entry: StoredSeriesEntry) = PostId(id.source, entry.entry.address)
        val cover = series.covers.address(stored.series)
        val session = when (id.source.seriesKind) {
            SeriesKind.MANGA -> {
                val posts = entries.map { chapterPost(stored.series, it.entry, cover) }
                val resume = entries.associate { postId(it) to it.resumePageIndex() } +
                    listOfNotNull(pageIndex?.let { posts[start].id to it })
                val numbered = entries.mapNotNull { entry ->
                    entry.entry.number?.takeIf { it >= 0f && it.isFinite() }?.let { postId(entry) to seriesChapterMark(stored.series.title, entry.entry.name, it) }
                }.toMap()
                val marks = withPictures(numbered, posts, series.downloads.leadPages(id).first(), stored.chapterLeadPage())
                val picked = pageIndex?.takeIf { explicitStart || it != entries[start].resumePageIndex() }?.let { posts[start].id }
                val fractions = entries.mapNotNull { entry ->
                    entry.resumePageOffset()?.let { postId(entry) to ViewerPageFraction(entry.resumePageIndex(), it) }
                }.toMap() - setOfNotNull(picked)
                ViewerSession(
                    posts, context, initialMediaIndices = resume,
                    series = ViewerSeries.Reading(stored.readingModeOrGuess(), fractions, viewerChapters(id.source, entries, listed), stored.pageLayout ?: PageLayout.SINGLE),
                    stripMarks = marks,
                )
            }
            SeriesKind.ANIME -> {
                val explicit = startPositionMs?.takeIf { it >= 0L }?.let { postId(entries[start]) to it }
                ViewerSession(
                    entries.map { episodePost(stored.series, it.entry, cover) }, context,
                    series = ViewerSeries.Watching(
                        startPositionsMs = entries.associate { postId(it) to it.resumePositionMs() } + listOfNotNull(explicit),
                        seriesTitle = stored.series.title,
                        explicitStartPosts = setOfNotNull(explicit?.first?.takeIf { explicitStart }),
                    ),
                )
            }
        }
        if (sessionId == null) session else session.copy(sessionId = sessionId)
    }

    suspend fun resolve(queryHash: String?, postId: PostId): Post? = posts(queryHash, postId) { entry -> flow { emit(media(entry)) } }.last()

    fun resolveUpdates(queryHash: String?, postId: PostId): Flow<Post?> = posts(queryHash, postId, SeriesSource::mediaUpdates)

    private fun posts(queryHash: String?, postId: PostId, lookUp: SeriesSource.(SeriesEntry) -> Flow<EntryMedia>): Flow<Post?> = flow {
        val id = checkNotNull(seriesIdOf(queryHash)) { "Not a series session" }
        val stored = checkNotNull(series.repository.series(id)) { "The series is not stored" }
        val address = postId.sourcePostId
        val downloaded = series.downloads.chapter(id, address)?.media
        val entry = checkNotNull(series.repository.listedEntry(id, address) ?: downloaded?.let { series.repository.storedEntry(id, address) }) {
            "This entry is no longer listed"
        }
        val kind = id.source.seriesKind
        val source = if (downloaded == null) source(id.source) else null
        if (source != null) series.log(if (kind == SeriesKind.ANIME) LOOKING_UP_EPISODE else LOOKING_UP_CHAPTER)
        val updates = downloaded?.let { flowOf(offlineEntryMedia(it)) } ?: checkNotNull(source).lookUp(entry.entry)
            .catch { error ->
                Diagnostics.report("series", "${id.source.id} ${kind.mediaName} failed to load: ${failureKinds(error)}")
                throw error
            }
        val cover = series.covers.address(stored.series)
        emitAll(
            updates.map { media ->
                when (media) {
                    is EntryMedia.Pages -> {
                        check(kind == SeriesKind.MANGA) { WRONG_MEDIA }
                        media.pages.takeIf { it.isNotEmpty() }?.let { chapterPost(stored.series, entry.entry, cover, it) }
                    }
                    is EntryMedia.Streams -> {
                        check(kind == SeriesKind.ANIME) { WRONG_MEDIA }
                        episodePost(stored.series, entry.entry, cover, media.streams).also { check(it.media.isNotEmpty()) { NO_STREAM } }
                    }
                }
            }.map { post -> post?.copy(id = postId) },
        )
    }

    fun recordPageProgress(session: ViewerSession, post: Post, page: Int, pageOffset: Float? = null) {
        if (isSeriesPeekQueryHash(session.context.queryHash)) return
        val id = seriesIdOf(session.context.queryHash) ?: return
        when (session.series) {
            is ViewerSeries.Reading -> if (post.media.isNotEmpty()) {
                series.scope.launch { series.pictures.compare(id, mapOf(post.id.sourcePostId to post.media.first())) }
                record { recordProgress(id, post.id.sourcePostId, page.toLong(), post.media.size.toLong(), pageOffset) }
            }
            is ViewerSeries.Watching -> record { recordProgress(id, post.id.sourcePostId, 0, null) }
            null -> Unit
        }
    }

    fun recordPlaybackProgress(session: ViewerSession, post: Post, progress: ViewerPlaybackProgress) {
        if (isSeriesPeekQueryHash(session.context.queryHash)) return
        if (session.series !is ViewerSeries.Watching) return
        val id = seriesIdOf(session.context.queryHash) ?: return
        record { recordProgress(id, post.id.sourcePostId, progress.positionMs, progress.durationMs.takeIf { it > 0 }) }
    }

    private fun record(write: suspend SeriesRepository.() -> Unit) {
        series.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressWrites.withLock {
                runCatchingPreservingCancellation { series.repository.write() }
                    .onFailure { Diagnostics.report("series", "Progress could not be saved", it) }
            }
        }
    }

    fun opened() {
        open.incrementAndGet()
    }

    fun closed() {
        if (open.decrementAndGet() > 0) return
        series.scope.launch {
            runCatchingPreservingCancellation { series.downloads.deleteRead { open.get() == 0 } }
                .onFailure { Diagnostics.report("series", "Read chapters could not be deleted", it) }
        }
    }

    suspend fun setReadingMode(session: ViewerSession, mode: GalleryReadingMode) {
        seriesIdOf(session.context.queryHash)?.let { series.repository.setReadingMode(it, mode) }
    }

    suspend fun setPageLayout(session: ViewerSession, layout: PageLayout) {
        seriesIdOf(session.context.queryHash)?.let { series.repository.setPageLayout(it, layout) }
    }

    fun stripMarks(session: ViewerSession): Flow<Map<PostId, ViewerStripMark>> {
        if (session.series !is ViewerSeries.Reading) return emptyFlow()
        val id = seriesIdOf(session.context.queryHash) ?: return emptyFlow()
        val leads = series.downloads.leadPages(id)
        return channelFlow {
            launch { leads.collectLatest { downloaded -> series.pictures.compare(id, downloaded.mapValues { it.value.first() }) } }
            combine(leads, series.pictures.leadPage(id)) { pages, lead -> withPictures(session.stripMarks, session.posts, pages, lead) }.collect { send(it) }
        }
    }

    fun choices(session: ViewerSession): Flow<SeriesChoices> {
        val seed = session.seriesChoices() ?: return emptyFlow()
        val id = seriesIdOf(session.context.queryHash) ?: return flowOf(seed)
        return series.repository.observeSeries(id)
            .mapNotNull { row -> row?.let { seed.copy(mode = it.readingModeOrGuess(), layout = it.pageLayout ?: PageLayout.SINGLE) } }
            .onStart { emit(seed) }
    }

    private suspend fun source(key: SourceKey) =
        checkNotNull(series.source(key)) { "The extension for this series is not installed" }
}

internal fun failureKinds(error: Throwable): String = generateSequence(error) { it.cause }.take(MAX_CAUSES).joinToString(" < ") { cause ->
    cause.javaClass.simpleName + ((cause as? SourceAdapterException)?.let { "(${it.reason})" } ?: "")
}

private fun viewerChapters(source: SourceKey, chapters: List<StoredSeriesEntry>, listed: List<StoredSeriesEntry>): Map<PostId, ViewerChapter> {
    val numbers = listed.mapNotNull { it.entry.number }
    var previous: Float? = null
    return chapters.map { chapter ->
        val number = chapter.entry.number.takeUnless { chapter.entry.numberedByVolume }
        val missing = missingChapters(previous, number, numbers)
        previous = if (chapter.entry.numberedByVolume) null else number?.takeIf { it.isFinite() && it >= 0f } ?: previous
        PostId(source, chapter.entry.address) to ViewerChapter(chapter.entry.title, missing)
    }.toMap()
}

private fun withPictures(marks: Map<PostId, ViewerStripMark>, posts: List<Post>, downloads: Map<String, List<ImageRef>>, lead: Int) =
    posts.associate { post ->
        val pages = downloads[post.id.sourcePostId].orEmpty()
        post.id to (marks[post.id] ?: ViewerStripMark()).copy(image = pages.getOrNull(lead) ?: pages.firstOrNull(), page = lead)
    }.filterValues { it != ViewerStripMark() }

internal fun seriesQueryHash(id: SeriesId, trackProgress: Boolean = true): String =
    "${if (trackProgress) SERIES_QUERY_PREFIX else SERIES_PEEK_QUERY_PREFIX}${id.source.id}:${id.address}"

internal fun isSeriesPeekQueryHash(queryHash: String?): Boolean = queryHash?.startsWith(SERIES_PEEK_QUERY_PREFIX) == true

internal fun seriesIdOf(queryHash: String?): SeriesId? {
    val prefix = listOf(SERIES_QUERY_PREFIX, SERIES_PEEK_QUERY_PREFIX).firstOrNull { queryHash?.startsWith(it) == true }
    val pieces = prefix?.let { queryHash?.removePrefix(it) }?.split(':', limit = 2)
    if (pieces == null || pieces.size != 2 || pieces[1].isEmpty()) return null
    return SourceKey.parse(pieces[0])?.let { SeriesId(it, pieces[1]) }
}

private fun StoredSeries.readingModeOrGuess() = seriesReadingMode(readingMode, series.genres, series.language)

private const val SERIES_QUERY_PREFIX = "series:"
private const val SERIES_PEEK_QUERY_PREFIX = "series-peek:"
private const val WRONG_MEDIA = "This extension served the wrong kind of media"
private const val NO_STREAM = "No stream found for this episode"
private const val LOOKING_UP_EPISODE = "Looking up an episode"
private const val LOOKING_UP_CHAPTER = "Looking up a chapter"

private val SeriesKind.mediaName get() = when (this) {
    SeriesKind.MANGA -> "chapter pages"
    SeriesKind.ANIME -> "episode streams"
}

internal fun seriesChapterMark(seriesTitle: String, name: String, number: Float): ViewerStripMark {
    val shown = if (number % 1f == 0f) number.toLong().toString() else number.toString()
    val named = Regex("""(?<![\d.])${Regex.escape(shown)}(?!\d|\.\d)""").containsMatchIn(name)
    return ViewerStripMark(shown, "$seriesTitle · ${if (named) name else "Chapter $shown, $name"}")
}

private const val MAX_CAUSES = 4
