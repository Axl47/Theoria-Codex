package com.theoriacodex.app.fixtures.series

import android.graphics.Bitmap
import com.theoriacodex.app.di.SeriesDependencies
import com.theoriacodex.app.series.ChapterPictures
import com.theoriacodex.app.series.NoSeriesShelves
import com.theoriacodex.data.android.room.RoomSeriesRepository
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.data.repository.DownloadScheduler
import com.theoriacodex.data.repository.FetchedFile
import com.theoriacodex.data.repository.FetchedText
import com.theoriacodex.data.repository.HlsPlaylist
import com.theoriacodex.data.repository.MediaFile
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.Opened
import com.theoriacodex.data.repository.Resume
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.SeriesTransport
import com.theoriacodex.data.repository.WaitsForWifi
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.ExtensionRepos
import com.theoriacodex.domain.series.ExtensionSetting
import com.theoriacodex.domain.series.ExtensionSourceSettings
import com.theoriacodex.domain.series.InstalledExtension
import com.theoriacodex.domain.series.NewExtensionRepo
import com.theoriacodex.domain.series.RepoListing
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.SeriesExtensions
import com.theoriacodex.domain.series.SeriesId
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

internal class FixtureSeriesStack(
    database: TheoriaRoomDatabase,
    offlineStore: OfflineMediaStore,
    scope: CoroutineScope,
    storageDirectory: File,
    episodeVideo: File,
) {
    private val episodeSubtitles = writeSubtitles(episodeVideo.resolveSibling("series-episode.vtt"))
    private val sources = listOf(fixtureMangaSource(), fixtureAnimeSource(episodeVideo.absolutePath, episodeSubtitles.absolutePath))
    private val repository = RoomSeriesRepository(database)
    private val downloads = SeriesDownloads(
        store = offlineStore,
        queueFile = File(storageDirectory, "series_download_queue.json"),
        repository = repository,
        source = { key: SourceKey -> sources.firstOrNull { it.key == key } },
        covers = SeriesCovers.Stored,
        transport = FixturePages { url, file -> withContext(Dispatchers.IO) { writeSolidPng(file, FixtureSeries.pageColor(url)) } },
        scheduler = NoScheduling,
        deleteAfterReading = { false },
    )

    val dependencies = SeriesDependencies(
        repository = OpensMayFail(repository),
        sources = { sources },
        source = { key -> sources.firstOrNull { it.key == key } },
        extensions = NoExtensions,
        repos = NoRepos,
        downloads = downloads,
        scope = scope,
        covers = SeriesCovers.Stored,
        log = {},
        loadedSources = { sources },
        pictures = ChapterPictures(repository),
        shelves = NoSeriesShelves,
        waitsForWifi = flowOf(WaitsForWifi()),
    )

    suspend fun seed() {
        repository.store(FixtureSeries.manga, FixtureSeries.chapters.map { it.entry })
        repository.setFollowed(FixtureSeries.manga.id, true)
        repository.setReadingMode(FixtureSeries.manga.id, GalleryReadingMode.LEFT_TO_RIGHT)
        repository.store(FixtureSeries.anime, listOf(FixtureSeries.episode))
        repository.setFollowed(FixtureSeries.anime.id, true)
        downloads.download(FixtureSeries.manga.id, FixtureSeries.chapters.map { it.address })
        val result = downloads.drain(automatic = false)
        check(result.failed.isEmpty()) { "Fixture chapters did not download: $result" }
    }

    private fun writeSubtitles(file: File): File = file.apply {
        writeText("WEBVTT\n\n00:00.000 --> 00:30.000 line:0\nFixture sign\n\n00:00.000 --> 00:30.000\nFixture dialogue\n")
    }

    private fun writeSolidPng(file: File, color: Int): String {
        val bitmap = Bitmap.createBitmap(PAGE_WIDTH, PAGE_HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return "image/png"
    }

    private companion object {
        const val PAGE_WIDTH = 320
        const val PAGE_HEIGHT = 480
    }
}

private class OpensMayFail(private val stored: SeriesRepository) : SeriesRepository by stored {
    override suspend fun listedEntry(id: SeriesId, address: String) =
        if (FixtureSeries.opensFail) error("Fixture open failure") else stored.listedEntry(id, address)
}

private class FixturePages(private val write: suspend (String, File) -> String) : SeriesTransport {
    override suspend fun page(url: String, into: File): String = write(url, into)

    override suspend fun file(
        url: String,
        headers: Map<String, String>,
        into: File,
        range: LongRange?,
        resume: Resume?,
        onOpen: suspend (Opened) -> Unit,
        onBytes: suspend (done: Long, total: Long?) -> Unit,
    ): FetchedFile = withContext(Dispatchers.IO) {
        val source = File(url)
        onOpen(Opened(url, validator = null, total = source.length()))
        onBytes(0L, source.length())
        source.copyTo(into, overwrite = true)
        onBytes(source.length(), source.length())
        FetchedFile(url)
    }

    override suspend fun text(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText = FetchedText(url, ByteArray(0))

    override fun playlist(text: String, baseUrl: String, parent: FetchedText?): HlsPlaylist? = null

    override fun recognise(file: File): MediaFile? = MediaFile("video/mp4", video = true, audio = true)

    override fun segment(file: File, preceding: ByteArray?): MediaFile? = MediaFile("video/mp2t", video = true, audio = true)

    override fun subtitle(bytes: ByteArray, vararg locations: String): String? = null

    override fun webvttSegment(bytes: ByteArray): Boolean = false

    override fun decodable(codecs: String?): Boolean = true

    override fun freeBytes(): Long = Long.MAX_VALUE
}

private object NoScheduling : DownloadScheduler {
    override suspend fun schedule(automatic: Boolean) = Unit

    override suspend fun ensureScheduled(automatic: Boolean) = Unit
}

private object NoExtensions : SeriesExtensions {
    override val revision = MutableStateFlow(0)
    override suspend fun installed() = emptyList<InstalledExtension>()
    override suspend fun setOn(id: String, signer: String, on: Boolean) = emptyList<InstalledExtension>()
    override suspend fun setLanguage(id: String, language: String, on: Boolean) = emptyList<InstalledExtension>()
    override suspend fun settings(id: String) = emptyList<ExtensionSourceSettings>()
    override suspend fun change(id: String, sourceId: String, setting: ExtensionSetting) = emptyList<ExtensionSourceSettings>()
}

private object NoRepos : ExtensionRepos {
    override suspend fun repos() = emptyList<ExtensionRepo>()
    override suspend fun add(repos: List<NewExtensionRepo>) = emptyMap<String, String>()
    override suspend fun restore(repos: List<ExtensionRepo>) = emptyMap<String, String>()
    override suspend fun remove(url: String) = Unit
    override suspend fun available(refresh: Boolean) = RepoListing(emptyList())
    override suspend fun install(repo: String, packageName: String): String? = null
    override suspend fun uninstall(id: String) = Unit
}
