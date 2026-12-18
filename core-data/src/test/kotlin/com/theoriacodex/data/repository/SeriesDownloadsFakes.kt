package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

internal class MediaSource(override val key: SourceKey, private val mediaOf: (SeriesEntry) -> EntryMedia) : SeriesSource {
    override val name = "Fake"
    override val language = "en"
    override suspend fun media(entry: SeriesEntry) = mediaOf(entry)
    override suspend fun popular(page: Int): SeriesPage = error("unused")
    override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>): SeriesPage = error("unused")
    override suspend fun details(series: Series): Series = series
    override suspend fun entries(series: Series, stored: List<SeriesEntry>) = SeriesEntries(emptyList())
}

internal class StoredSeriesFake(private val stored: List<StoredSeries>, private val entries: List<StoredSeriesEntry>) : SeriesRepository {
    override suspend fun series(id: SeriesId) = stored.firstOrNull { it.series.id == id }
    override suspend fun entries(id: SeriesId) = entries
    override fun observeFollowed(): Flow<List<FollowedSeries>> = emptyFlow()
    override fun observeSeries(id: SeriesId): Flow<StoredSeries?> = emptyFlow()
    override fun observeEntries(id: SeriesId): Flow<List<StoredSeriesEntry>> = emptyFlow()
    override suspend fun store(series: Series, entries: List<SeriesEntry>?) = emptyList<SeriesEntry>()
    override suspend fun moveSeries(from: SeriesId, to: Series, entries: List<SeriesEntry>) = false
    override suspend fun storeEntries(id: SeriesId, entries: List<SeriesEntry>, seriesMemo: String?) = emptyList<SeriesEntry>()
    override suspend fun setFollowed(id: SeriesId, followed: Boolean) = Unit
    override suspend fun setReadingMode(id: SeriesId, mode: GalleryReadingMode) = Unit
    override suspend fun setPageLayout(id: SeriesId, layout: PageLayout) = Unit
    override suspend fun setDownloadNewChapters(id: SeriesId, on: Boolean) = Unit
    override suspend fun setPreferredGroup(id: SeriesId, group: String?) = Unit
    override suspend fun setChaptersShareFirstPage(id: SeriesId) = Unit
    override suspend fun setAllRead(id: SeriesId, read: Boolean) = EntryProgressRestore()
    override suspend fun setEntriesRead(id: SeriesId, entryAddresses: List<String>, read: Boolean) = EntryProgressRestore()
    override suspend fun restoreProgress(id: SeriesId, restore: EntryProgressRestore) = Unit
    override suspend fun recordProgress(id: SeriesId, entryAddress: String, position: Long, length: Long?, pageOffset: Float?) = Unit
}

internal class MovingSeriesFake(
    private val catalog: StoredSeriesFake,
    private val pause: suspend () -> Unit = {},
) : SeriesRepository by catalog {
    val gone = mutableSetOf<SeriesId>()
    override suspend fun series(id: SeriesId) = catalog.series(id).takeIf { id !in gone }
    override suspend fun moveSeries(from: SeriesId, to: Series, entries: List<SeriesEntry>): Boolean {
        pause()
        gone += from
        pause()
        return true
    }
}

internal open class EpisodeDownloadHarness(
    root: File,
    entries: List<StoredSeriesEntry>,
    scope: TestScope,
    val transport: FakeSeriesTransport,
    stored: List<StoredSeries> = listOf(StoredSeries(Series(SERIES, "Title"))),
    repository: SeriesRepository = StoredSeriesFake(stored, entries),
) {
    var streams: () -> List<MediaStream> = { emptyList() }
    var mediaCalls = 0
    var sourceLookups = 0
    var onLookup: () -> Unit = {}
    var now = 0L
    var off: Set<SourceKey> = emptySet()
    val scheduled = mutableListOf<String>()
    val store = OfflineMediaStore(root.resolve("downloads"), StandardTestDispatcher(scope.testScheduler))
    val downloads = SeriesDownloads(
        store = store,
        queueFile = root.resolve("queue.json"),
        repository = repository,
        source = { key ->
            sourceLookups++
            onLookup()
            MediaSource(key) { entry ->
                mediaCalls++
                if (entry.address == "/p1") EntryMedia.Pages(listOf(ImageRef(url = "https://video.test/p1.png", localPath = null, mime = null))) else EntryMedia.Streams(streams())
            }.takeIf { key !in off }
        },
        covers = { null },
        transport = transport,
        scheduler = object : DownloadScheduler {
            override suspend fun schedule(automatic: Boolean) {
                scheduled += if (automatic) "automatic" else "user"
            }

            override suspend fun ensureScheduled(automatic: Boolean) = Unit
        },
        deleteAfterReading = { false },
        files = AtomicJsonFileStore(StandardTestDispatcher(scope.testScheduler)),
        clock = { now },
    )

    suspend fun drain(entry: String = "/e1", onProgress: suspend (DrainProgress) -> Unit = {}): DrainResult {
        downloads.download(SERIES, listOf(entry))
        return downloads.drain(automatic = false, onProgress)
    }

    suspend fun queued(id: SeriesId = SERIES): Set<String> = downloads.states(id).first().filterValues { it is ChapterDownload.Queued }.keys

    suspend fun saved(entry: String = "/e1"): Post = checkNotNull(downloads.chapter(SERIES, entry))

    companion object {
        val SERIES = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/anime/1")
    }
}

internal fun FakeSeriesTransport.serve(url: String, playlist: HlsPlaylist) {
    val text = "#EXTM3U\n#$url\n"
    bodies[url] = text.encodeToByteArray()
    playlists[text] = playlist
}
