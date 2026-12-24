package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.media.SeriesHttpTransport
import com.theoriacodex.data.repository.DownloadScheduler
import com.theoriacodex.data.repository.DrainResult
import com.theoriacodex.data.repository.EntryProgressRestore
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.HLS_MIME
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.offlineEntryMedia
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.PageLayout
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EpisodeDownloadDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.cacheDir, "episode-download-device-test").apply { deleteRecursively() }
    private val series = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/anime")
    private val pool get() = deviceTestInfrastructure.viewerVideoPlayerPool

    @After fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun anEncryptedPlaylistWithSeparateAudioDownloadsThenPlaysAndSeeksOfflineWithItsSubtitle_adr_0255() {
        val episode = download { base ->
            listOf(
                MediaStream(
                    url = "$base/hls/with-audio.m3u8",
                    label = "1080p",
                    mime = HLS_MIME,
                    headers = STREAM_FIXTURE_HEADERS,
                    subtitles = listOf(MediaTrack("$base/subtitles/en.vtt", "English")),
                ),
            )
        }

        assertEquals(HLS_MIME, episode.mime)
        playOffline(episode, subtitle = "English")
    }

    @Test
    fun aSilentPlaylistWhoseSeparateAudioIsGoneIsSkippedForADirectFileThatPlaysOffline_adr_0255() {
        val episode = download { base ->
            listOf(
                MediaStream(
                    url = "$base/episode",
                    label = "HLS",
                    mime = HLS_MIME,
                    headers = STREAM_FIXTURE_HEADERS,
                    audioTracks = listOf(MediaTrack("$base/hls/gone.m3u8", "Japanese")),
                ),
                MediaStream(url = "$base/clip.mp4", label = "720p", headers = STREAM_FIXTURE_HEADERS),
            )
        }

        assertEquals("video/mp4", episode.mime)
        playOffline(episode, subtitle = null)
    }

    @Test
    fun aFragmentedPlaylistWhoseInitSegmentCarriesVideoAndAudioPassesTheTrackCheckAndPlaysOffline_adr_0255() {
        val episode = download { base ->
            listOf(
                MediaStream(
                    url = "$base/fmp4/index.m3u8",
                    label = "720p",
                    mime = HLS_MIME,
                    headers = STREAM_FIXTURE_HEADERS,
                    audioTracks = listOf(MediaTrack("$base/hls/audio.m3u8", "Japanese")),
                ),
            )
        }

        assertEquals(HLS_MIME, episode.mime)
        playOffline(episode, subtitle = null)
    }

    @Test
    fun anInterruptedSegmentedEpisodeResumesAndFetchesOnlyTheMissingParts_adr_0298() {
        runBlocking {
            val routes = routes()
            val gate = CountDownLatch(1)
            val held = listOf("/hls/audio1.ts", "/hls/audio2.ts")
            val gated = routes + held.associateWith { FixtureRoute.Gated((routes.getValue(it) as FixtureRoute.Body).bytes, gate) }
            val streams = { base: String -> listOf(MediaStream("$base/hls/with-audio.m3u8", "1080p", mime = HLS_MIME, headers = STREAM_FIXTURE_HEADERS)) }
            val episode = StreamFixtureServer(gated).use { server ->
                val stopped = downloads(server, streams)
                stopped.download(series, listOf("/e1"))
                val run = launch(Dispatchers.IO) { stopped.drain(automatic = false) }
                withTimeout(INTERRUPT_TIMEOUT_MS) { while (stagedSegments().size < FINISHED_SEGMENTS) delay(20L) }
                run.cancelAndJoin()
                val finished = stagedSegments()
                val requested = server.paths().size
                gate.countDown()

                val resumed = downloads(server, streams)
                resumed.resume()
                assertEquals(finished, stagedSegments())
                assertEquals(DrainResult(downloaded = 1), resumed.drain(automatic = false))
                assertEquals(held, server.paths().drop(requested).filter { it.endsWith(".ts") }.sorted())
                savedStream(resumed)
            }

            assertEquals(emptyList<String>(), stagedSegments())
            playOffline(episode, subtitle = null)
        }
    }

    @Test
    fun anEpisodeWithAnExternalAudioTrackDownloadsThenPlaysEitherTrackOffline_adr_0298() {
        val episode = download { base ->
            val audio = listOf(MediaTrack("$base/hls/audio.m3u8", "Japanese"), MediaTrack("$base/hls/audio0.ts", "English"))
            listOf(MediaStream("$base/episode", "1080p", mime = HLS_MIME, headers = STREAM_FIXTURE_HEADERS, audioTracks = audio))
        }

        assertTrue(episode.audioTracks.toString(), episode.audioTracks.all { File(it.url).isFile })
        playOffline(episode, subtitle = null) { player ->
            assertEquals(listOf("Japanese", "English"), onMain { player.playbackTracks().audio.map { it.label } })
            for (label in listOf("English", "Japanese")) {
                onMain {
                    player.chooseTracks(PlaybackTrackChoice(audioLabel = label))
                    player.seekTo(0L)
                }
                awaitOnMain { player.currentPosition in PLAYED_PAST_SEEK_MS..<FIRST_SEGMENT_MS && player.selectedAudio() == listOf(label) || player.playerError != null }
                onMain { assertNull(player.playerError) }
            }
        }
    }

    @Test
    fun anEpisodeWithInManifestSubtitlesDownloadsThenShowsTheirCuesOffline_adr_0298() {
        val episode = download { base ->
            val audio = listOf(MediaTrack("$base/hls/audio.m3u8", "Japanese"))
            listOf(MediaStream("$base/hls/master-subs.m3u8", "1080p", mime = HLS_MIME, headers = STREAM_FIXTURE_HEADERS, audioTracks = audio))
        }

        assertEquals(emptyList<MediaTrack>(), episode.subtitles)
        val shownAt = checkNotNull(playOffline(episode, subtitle = "English", cue = MANIFEST_CUE))
        assertTrue("shown at $shownAt", shownAt >= MANIFEST_CUE_EARLIEST_MS)
    }

    private fun Player.selectedAudio() = playbackTracks().audio.filter { it.selected }.map { it.label }

    private fun stagedSegments(): List<String> = File(root, "store").listFiles().orEmpty().filter { it.name.startsWith(".partial-") }
        .flatMap { it.list().orEmpty().toList() }.filter { it.endsWith(".ts") }.sorted()

    private fun download(streams: (String) -> List<MediaStream>): MediaStream = runBlocking {
        StreamFixtureServer(routes()).use { server ->
            val downloads = downloads(server, streams)
            downloads.download(series, listOf("/e1"))
            assertEquals(DrainResult(downloaded = 1), downloads.drain(automatic = false))
            assertTrue(server.requests.all { it.authorised })
            savedStream(downloads)
        }
    }

    private fun routes(): Map<String, FixtureRoute> {
        val assets = instrumentation.context.assets
        return streamFixtureRoutes(assets) + mapOf(
            "/hls/with-audio.m3u8" to FixtureRoute.Body(WITH_AUDIO.encodeToByteArray()),
            "/clip.mp4" to FixtureRoute.Body(assets.open("looping-clip.mp4").use { it.readBytes() }),
        ) + assets.list(FMP4_FIXTURE).orEmpty().associate { name ->
            "/fmp4/$name" to FixtureRoute.Body(assets.open("$FMP4_FIXTURE/$name").use { it.readBytes() })
        }
    }

    private fun downloads(server: StreamFixtureServer, streams: (String) -> List<MediaStream>) = SeriesDownloads(
        store = OfflineMediaStore(File(root, "store")),
        queueFile = File(root, "queue.json"),
        repository = OneEpisode(StoredSeries(Series(series, "Fixture anime"))),
        source = { key -> EpisodeSource(key, streams(server.base)) },
        covers = { null },
        transport = SeriesHttpTransport(OkHttpClient(), root),
        scheduler = NoScheduling,
        deleteAfterReading = { false },
    )

    private suspend fun savedStream(downloads: SeriesDownloads): MediaStream {
        val media = checkNotNull(downloads.chapter(series, "/e1")).media
        return (offlineEntryMedia(media) as EntryMedia.Streams).streams.single()
    }

    private fun playOffline(stream: MediaStream, subtitle: String?, cue: String = FIXTURE_CUE, then: (ExoPlayer) -> Unit = {}): Long? {
        val request = VideoPlaybackRequest(stream.url, stream.headers, stream.mime, stream.subtitles, stream.audioTracks, cache = false)
        val lease = onMain { pool.acquire(request, loop = false) }
        val player = lease.player
        val cues: MutableMap<String, Long> = ConcurrentHashMap()
        val listener = object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                cueGroup.cues.mapNotNull { it.text?.toString() }.forEach { cues.putIfAbsent(it, player.currentPosition) }
            }
        }
        onMain { player.addListener(listener) }
        try {
            awaitOnMain { player.playbackState == Player.STATE_READY || player.playerError != null }
            onMain { assertNull(player.playerError) }
            subtitle?.let { label -> onMain { player.chooseTracks(PlaybackTrackChoice(PlaybackTrackChoice.Subtitle.Labelled(label))) } }
            val target = onMain { player.duration * 6 / 10 }
            onMain {
                player.seekTo(target)
                player.play()
            }
            awaitOnMain { player.currentPosition > target + PLAYED_PAST_SEEK_MS || player.playerError != null }
            onMain { assertNull(player.playerError) }
            if (subtitle != null) awaitOnMain { cue in cues || player.playerError != null }

            onMain {
                assertNull(player.playerError)
                assertTrue(player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected })
            }
            if (subtitle != null) assertTrue(cues.toString(), cue in cues)
            then(player)
            return cues[cue]
        } finally {
            onMain {
                player.removeListener(listener)
                pool.recycle(lease)
            }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun awaitOnMain(timeoutMs: Long = 15_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!onMain(condition)) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for playback" }
            Thread.sleep(20L)
        }
    }

    private class OneEpisode(private val stored: StoredSeries) : SeriesRepository {
        override suspend fun series(id: SeriesId) = stored.takeIf { it.series.id == id }
        override suspend fun entries(id: SeriesId) = listOf(StoredSeriesEntry(SeriesEntry("/e1", "Episode 1"), sourceOrder = 0, firstSeenAtEpochMs = 0L))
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

    private class EpisodeSource(override val key: SourceKey, private val streams: List<MediaStream>) : SeriesSource {
        override val name = "Fixture"
        override val language = "en"
        override suspend fun media(entry: SeriesEntry) = EntryMedia.Streams(streams)
        override suspend fun popular(page: Int): SeriesPage = error("unused")
        override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>): SeriesPage = error("unused")
        override suspend fun details(series: Series): Series = series
        override suspend fun entries(series: Series, stored: List<SeriesEntry>) = SeriesEntries(emptyList())
    }

    private object NoScheduling : DownloadScheduler {
        override suspend fun schedule(automatic: Boolean) = Unit

        override suspend fun ensureScheduled(automatic: Boolean) = Unit
    }

    private companion object {
        const val FINISHED_SEGMENTS = 3
        const val INTERRUPT_TIMEOUT_MS = 10_000L
        const val FIXTURE_CUE = "Fixture cue"
        const val MANIFEST_CUE = "Manifest cue two"
        const val FIRST_SEGMENT_MS = 2_000L
        const val MANIFEST_CUE_EARLIEST_MS = 2_900L
        const val FMP4_FIXTURE = "fmp4-fixture"
        const val PLAYED_PAST_SEEK_MS = 300L
        val WITH_AUDIO = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",DEFAULT=YES,URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=60000,RESOLUTION=160x90,AUDIO="aud"
            video.m3u8
        """.trimIndent() + "\n"
    }
}
