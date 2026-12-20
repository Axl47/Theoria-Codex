package com.theoriacodex.extensionhost

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.UnsupportedEntriesException
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostUnavailableException
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Headers
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AniyomiSeriesSourceTest {
    private val sourceHeaders = mapOf("User-Agent" to "FakeBrowser/1.0", "Referer" to "https://anime.example/")

    @Test
    fun `an anime source and a manga source with the same number are different sources (ADR 0056)`() {
        val anime = AniyomiSeriesSource(ServerSource(), HostServices(ExtensionImages()))

        assertEquals("custom_aniyomi_7", anime.key.id)
        assertEquals(SeriesKind.ANIME, anime.kind)
        assertNotEquals(MihonKind.sourceKey(7), anime.key)
    }

    @Test
    fun `a stored cover is tagged without loading the extension, and fetched through the source's own client with its headers (ADR 0007)`() {
        val asked = mutableListOf<Request>()
        val source = object : FakeAnimeSource() {
            override val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(answering { request -> asked += request; cannedResponse(request) }).build()
        }
        val loaded = mutableListOf<SourceKey>()
        lateinit var images: ExtensionImages
        images = ExtensionImages { key ->
            loaded += key
            images.publish(listOf(AniyomiKind.hosted(source, HostServices(images))))
        }
        val key = AniyomiKind.sourceKey(source.id)
        val tagged = checkNotNull(images.address(Series(SeriesId(key, "/a/1"), "Show", coverUrl = "https://img.example/c.jpg")))
        assertTrue(loaded.isEmpty())

        OkHttpClient.Builder().addInterceptor(images).build().newCall(Request.Builder().url(tagged).build()).execute().close()

        assertEquals(listOf(key), loaded)
        assertEquals(listOf("https://img.example/c.jpg"), asked.map { it.url.toString() })
        assertEquals("FakeBrowser/1.0", asked.single().header("User-Agent"))
    }

    @Test
    fun `a series' web page is the one the source builds for it`() {
        val series = AniyomiSeriesSource(object : FakeAnimeSource() {}, HostServices(ExtensionImages()))

        assertEquals("https://anime.example/a/1", series.webUrl(Series(SeriesId(series.key, "/a/1"), "Show")))
        assertTrue(series.acceptsAddress("/a/1"))
        assertFalse(series.acceptsAddress(".evil.example/a/1"))
        assertFalse(series.acceptsAddress("https://evil.example/a/1"))
    }

    @Test
    fun `every server's streams come in the source's preferred order, and a stream without headers gets the source's (ADR 0007, 0055)`() = runBlocking {
        val source = ServerSource(
            servers = listOf(Hoster(hosterName = "Server A"), Hoster(hosterName = "Server B", videoList = listOf(Video("https://b.example/v.mp4", "Server B 480p", preferred = true)))),
            videos = mapOf(
                "Server A" to {
                    listOf(
                        Video(
                            "https://a.example/hls/master.m3u8",
                            "1080p",
                            headers = headersOf("Referer", "https://a.example/"),
                            subtitleTracks = listOf(Track("https://a.example/en.vtt", "English")),
                            audioTracks = listOf(Track("https://a.example/ja.m4a", "Japanese")),
                        ),
                        Video("https://a.example/720.mp4", "720p"),
                        Video("https://a.example/480.mp4", "480p HLS"),
                        Video("https://a.example/play?id=360", "360p HLS"),
                    )
                },
            ),
        )

        val media = streamsOf(source)

        assertEquals(
            listOf(
                MediaStream("https://b.example/v.mp4", "Server B 480p", headers = sourceHeaders),
                MediaStream("https://a.example/720.mp4", "720p · Server A", headers = sourceHeaders),
                MediaStream(
                    "https://a.example/hls/master.m3u8",
                    "1080p · Server A",
                    mime = "application/x-mpegURL",
                    headers = mapOf("Referer" to "https://a.example/"),
                    subtitles = listOf(MediaTrack("https://a.example/en.vtt", "English")),
                    audioTracks = listOf(MediaTrack("https://a.example/ja.m4a", "Japanese")),
                ),
                MediaStream("https://a.example/480.mp4", "480p HLS · Server A", headers = sourceHeaders),
                MediaStream("https://a.example/play?id=360", "360p HLS · Server A", mime = "application/x-mpegURL", headers = sourceHeaders),
            ),
            media,
        )
    }

    @Test
    fun `every server of an episode is asked at once (ADR 0055)`() = runBlocking {
        val names = (1..18).map { "S$it" }
        val arrived = CountDownLatch(names.size)
        val source = ServerSource(
            servers = names.map { Hoster(hosterName = it) },
            videos = names.associateWith { name ->
                suspend {
                    arrived.countDown()
                    check(arrived.await(2, TimeUnit.SECONDS)) { "$name was asked alone" }
                    listOf(Video("https://$name.example/v.mp4", "720p"))
                }
            },
        )

        assertEquals(names.map { "720p · $it" }.toSet(), streamsOf(source).map { it.label }.toSet())
    }

    @Test
    fun `two servers offering equal videos each keep their own (ADR 0055)`() = runBlocking {
        val source = ServerSource(
            servers = listOf(Hoster(hosterName = "A"), Hoster(hosterName = "B")),
            videos = mapOf("A" to { listOf(Video("https://same.example/v.mp4", "720p")) }, "B" to { listOf(Video("https://same.example/v.mp4", "720p")) }),
        )

        assertEquals(listOf("720p · A", "720p · B"), streamsOf(source).map { it.label })
    }

    @Test
    fun `by default a server gets 6 s and the server list 50 s, which fit inside the Viewer's 60 s episode wait (ADR 0055)`() {
        val limits = AniyomiSeriesSource(ServerSource(), HostServices(ExtensionImages())).streams.limits

        assertEquals(AniyomiStreams.Limits(serverMs = 6_000L, listMs = 50_000L), limits)
        assertTrue(limits.listMs + limits.serverMs <= VIEWER_EPISODE_WAIT_MS)
    }

    @Test
    fun `the server list is cut off at its own limit while the source still holds it (ADR 0055)`() = runBlocking {
        val release = CountDownLatch(1)
        val stuckList = object : FakeAnimeSource() {
            override suspend fun getHosterList(episode: SEpisode): List<Hoster> {
                release.await(5, TimeUnit.SECONDS)
                return emptyList()
            }
        }
        try {
            val series = AniyomiSeriesSource(stuckList, HostServices(ExtensionImages()), AniyomiStreams.Limits(listMs = 200))
            val failure = within(2.seconds) { assertFailsWith<SourceAdapterException> { series.media(SeriesEntry("/episode/1", "Episode 1")) } }

            assertEquals("No server answered in time", failure.message)
            assertEquals(1L, release.count)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a server cut off beside servers with no videos is a timeout, not an empty answer (ADR 0055)`() = runBlocking {
        val source = ServerSource(
            servers = listOf(Hoster(hosterName = "Empty"), Hoster(hosterName = "Stuck")),
            videos = mapOf("Empty" to { emptyList() }, "Stuck" to { Thread.sleep(STUCK_MS); emptyList() }),
        )

        val failure = within(2.seconds) { assertFailsWith<SourceAdapterException> { streamsOf(source, serverLimitMs = 200) } }

        assertEquals(SourceFailureReason.NETWORK to "No server answered in time", failure.reason to failure.message)
    }

    @Test
    fun `a virtual machine error from a server's lookup is not taken for that server's failure (ADR 0060, 0280)`() = runBlocking {
        val source = ServerSource(
            servers = listOf(Hoster(hosterName = "Fine"), Hoster(hosterName = "Broken")),
            videos = mapOf("Fine" to { listOf(Video("https://fine.example/v.mp4", "720p")) }, "Broken" to { throw OutOfMemoryError("extension") }),
        )

        val fatals = mutableListOf<Throwable>()

        assertEquals("extension", assertFailsWith<OutOfMemoryError> { streamsOf(source, fatal = { fatals += it }) }.message)
        assertEquals(listOf("extension"), fatals.map { it.message })
    }

    @Test
    fun `an anime source gets back the episode it listed (ADR 0064)`() = runBlocking {
        val listed = SEpisode.create().apply { url = "/e/1"; name = "Episode 1" }
        val source = ServerSource(episodes = listOf(listed))
        val series = AniyomiSeriesSource(source, HostServices(ExtensionImages()))

        val entry = series.entries(Series(SeriesId(series.key, "/a/1"), "Show"), emptyList()).entries.single()
        series.media(entry)

        assertSame(listed, source.serversAskedFor.single())
    }

    @Test
    fun `anime details only add to what the listing said (ADR 0064)`() = runBlocking {
        val listing = anime("/a/1", "Show").apply { thumbnail_url = "https://c.test/1.jpg"; author = "Listed" }
        val source = ServerSource(listing = listOf(listing), details = { SAnime.create().apply { title = " "; thumbnail_url = " "; author = ""; description = "New" } })
        val series = AniyomiSeriesSource(source, HostServices(ExtensionImages()))

        val opened = series.details(series.popular(1).series.single())

        assertEquals(listOf("Show", "https://c.test/1.jpg", "Listed", "New"), listOf(opened.title, opened.coverUrl, opened.author, opened.description))
    }

    @Test
    fun `a source with only the older single call answers through it without a request, its addresses asked for where it left them out (ADR 0055)`() = runBlocking {
        val source = SingleCallSource {
            listOf(Video(url = "https://old.example/watch/1", quality = "360p", videoUrl = null), Video("https://old.example/480.mp4", "480p", "https://old.example/480.mp4"))
        }

        assertEquals(
            listOf(MediaStream("https://old.example/watch/1.mp4", "360p", headers = sourceHeaders), MediaStream("https://old.example/480.mp4", "480p", headers = sourceHeaders)),
            streamsOf(source),
        )
    }

    @Test
    fun `a server that ignores cancellation delays neither the answer nor a caller that stops waiting (ADR 0055, 0060)`() = runBlocking {
        val stuck: suspend () -> List<Video> = { Thread.sleep(STUCK_MS); emptyList() }
        val fastAndStuck = ServerSource(
            servers = listOf(Hoster(hosterName = "Fast"), Hoster(hosterName = "Stuck")),
            videos = mapOf("Fast" to { listOf(Video("https://fast.example/v.mp4", "720p")) }, "Stuck" to stuck),
        )
        val answered = within(2.seconds) { streamsOf(fastAndStuck, serverLimitMs = 200) }
        assertEquals(listOf("720p · Fast"), answered.map { it.label })

        val onlyStuck = ServerSource(servers = listOf(Hoster(hosterName = "Stuck")), videos = mapOf("Stuck" to stuck))
        val failure = within(2.seconds) { assertFailsWith<SourceAdapterException> { streamsOf(onlyStuck, serverLimitMs = 200) } }
        assertEquals(SourceFailureReason.NETWORK, failure.reason)

        for (source in listOf(onlyStuck, SingleCallSource(stuck))) {
            val lookup = async(Dispatchers.Default) { streamsOf(source) }
            delay(100)
            within(1.seconds) { lookup.cancelAndJoin() }
        }
    }

    @Test
    fun `a dead server is interrupted at its limit, and an episode queued behind it still gets its own full limits (ADR 0055, 0060)`() = runBlocking {
        val deadStarted = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val never = CountDownLatch(1)
        val dead = ServerSource(
            servers = listOf(Hoster(hosterName = "Dead")),
            videos = mapOf(
                "Dead" to {
                    deadStarted.countDown()
                    try {
                        never.await()
                    } catch (stopped: InterruptedException) {
                        interrupted.countDown()
                        throw stopped
                    }
                    emptyList()
                },
            ),
        )
        val live = ServerSource(servers = listOf(Hoster(hosterName = "Live")), videos = mapOf("Live" to { listOf(Video("https://live.example/v.mp4", "720p")) }))
        val oneThread = HostServices(ExtensionImages(), detached = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)))
        val limits = AniyomiStreams.Limits(serverMs = 300, listMs = 5_000)
        try {
            val first = async(Dispatchers.Default) { runCatching { AniyomiSeriesSource(dead, oneThread, limits).media(SeriesEntry("/episode/1", "Episode 1")) } }
            check(deadStarted.await(5, TimeUnit.SECONDS))

            val second = AniyomiSeriesSource(live, oneThread, limits).media(SeriesEntry("/episode/2", "Episode 2")) as EntryMedia.Streams

            assertEquals(listOf("720p · Live"), second.streams.map { it.label })
            assertTrue(interrupted.await(5, TimeUnit.SECONDS))
            assertEquals("No server answered in time", first.await().exceptionOrNull()?.message)
        } finally {
            never.countDown()
        }
    }

    @Test
    fun `a stub the extension left unwritten and its own timeout fail only their own call`() = runBlocking {
        val source = ServerSource(
            servers = listOf(Hoster(hosterName = "Unwritten"), Hoster(hosterName = "Impatient"), Hoster(hosterName = "Fine")),
            videos = mapOf(
                "Unwritten" to { TODO() },
                "Impatient" to { withTimeout(1) { delay(1_000) }; emptyList() },
                "Fine" to { listOf(Video("https://fine.example/v.mp4", "720p")) },
            ),
        )
        assertEquals(listOf("720p · Fine"), streamsOf(source).map { it.label })

        val unwritten = object : FakeAnimeSource() {
            override suspend fun getPopularAnime(page: Int): AnimesPage = TODO()
        }
        val failure = assertFailsWith<SourceAdapterException> { AniyomiSeriesSource(unwritten, HostServices(ExtensionImages())).popular(1) }
        assertEquals(SourceFailureReason.UNKNOWN, failure.reason)
    }

    @Test
    fun `a browser check behind every video is the answer, and one that stopped a server is heard even when another answers (ADR 0055)`() = runBlocking {
        val heard = mutableListOf<String>()
        val challenged = Hoster(hosterName = "Checked", videoList = listOf(Video(url = "https://checked.example/watch/1", quality = "720p", videoUrl = null)))
        val checkedOrBroken = ServerSource(
            servers = listOf(Hoster(hosterName = "Broken"), challenged),
            videos = mapOf("Broken" to { throw IOException("Gone") }),
            addressOf = { throw HostUnavailableException("checked.example", HostOutageKind.CHALLENGE) },
        )
        val failure = assertFailsWith<SourceAdapterException> { streamsOf(checkedOrBroken, onChallenged = { heard += it }) }
        assertTrue(failure.isBrowserCheck())
        assertEquals(listOf("checked.example"), heard)

        heard.clear()
        val checkedAndFine = ServerSource(
            servers = listOf(challenged, Hoster(hosterName = "Fine", videoList = listOf(Video("https://fine.example/v.mp4", "720p")))),
            addressOf = { throw HostUnavailableException("checked.example", HostOutageKind.CHALLENGE) },
        )
        assertEquals(listOf("720p · Fine"), streamsOf(checkedAndFine, onChallenged = { heard += it }).map { it.label })
        assertEquals(listOf("checked.example"), heard)
    }

    @Test
    fun `servers that answer with no videos give no streams, which is no failure (ADR 0055)`() = runBlocking {
        assertEquals(emptyList<MediaStream>(), streamsOf(ServerSource(servers = listOf(Hoster(hosterName = "Empty")), videos = mapOf("Empty" to { emptyList() }))))
        assertEquals(emptyList<MediaStream>(), streamsOf(ServerSource()))
    }

    @Test
    fun `a season-grouped anime lists every season newest first, each episode addressed and named within its season (ADR 0055, 0064, 0256)`() = runBlocking {
        val first = SEpisode.create().apply { url = "/e/1"; name = "Episode 1"; episode_number = 1f }
        val reused = SEpisode.create().apply { url = "/e/1"; name = "Episode 1"; episode_number = 1f }
        val source = ServerSource(
            listing = listOf(anime("/a/1", "Show")),
            details = { SAnime.create().apply { fetch_type = FetchType.Seasons } },
            seasons = listOf(season("/s/1", "Part", 1.0), season("/s/2", "Part", 2.0), season("/s/0", " ", 0.0)),
            episodesOf = { season -> mapOf("/s/1" to listOf(first), "/s/2" to listOf(reused))[season.url].orEmpty() },
        )
        val series = AniyomiSeriesSource(source, HostServices(ExtensionImages()))

        val opened = series.details(series.popular(1).series.single())
        series.popular(1)
        val entries = series.entries(opened, emptyList()).entries

        assertEquals(
            listOf(SeriesEntry("/s/2\n/e/1", "Episode 1", 1f, season = "Part (2)"), SeriesEntry("/s/1\n/e/1", "Episode 1", 1f, season = "Part")),
            entries,
        )
        assertEquals(1, source.detailsAsked)
        series.media(entries.last())
        assertSame(first, source.serversAskedFor.single())
        val cold = AniyomiSeriesSource(source, HostServices(ExtensionImages()))
        cold.media(entries.first())
        assertEquals(listOf("/e/1", "Episode 1"), source.serversAskedFor.last().let { listOf(it.url, it.name) })
        assertEquals(entries, cold.entries(Series(SeriesId(cold.key, "/a/1"), "Show"), emptyList()).entries)
        assertEquals(2, source.detailsAsked)
    }

    @Test
    fun `a season that fails keeps its stored episodes, and the refresh fails only when every season does (ADR 0256)`() = runBlocking {
        var down = setOf("/s/1")
        val source = ServerSource(
            details = { SAnime.create().apply { fetch_type = FetchType.Seasons } },
            seasons = listOf(season("/s/1", "One", 1.0), season("/s/2", "Two", 2.0)),
            episodesOf = { season ->
                when {
                    season.url !in down -> listOf(SEpisode.create().apply { url = "/e/new"; name = "New" })
                    season.url == "/s/2" -> throw HostUnavailableException("checked.example", HostOutageKind.CHALLENGE)
                    else -> throw IOException("down")
                }
            },
        )
        val series = AniyomiSeriesSource(source, HostServices(ExtensionImages()))
        val show = Series(SeriesId(series.key, "/a/1"), "Show")
        val stored = listOf(SeriesEntry("/s/1\n/e/old", "Old", season = "Before"), SeriesEntry("/s/10\n/e/other", "Other"))

        val partly = series.entries(show, stored)
        assertEquals(listOf(SeriesEntry("/s/2\n/e/new", "New", season = "Two"), SeriesEntry("/s/1\n/e/old", "Old", season = "One")), partly.entries)
        assertTrue(partly.partial)
        down = setOf("/s/1", "/s/2")
        assertTrue(assertFailsWith<SourceAdapterException> { series.entries(show, stored) }.isBrowserCheck())
        val blankSeasons = ServerSource(
            details = { SAnime.create().apply { fetch_type = FetchType.Seasons } },
            seasons = listOf(season("", "Blank", 1.0), season(" ", "Blank too", 2.0)),
            episodes = listOf(SEpisode.create().apply { url = "/e/1"; name = "E" }),
        )
        val blank = AniyomiSeriesSource(blankSeasons, HostServices(ExtensionImages()))
        assertTrue(runCatching { blank.entries(Series(SeriesId(blank.key, "/a/2"), "Other"), emptyList()) }.isFailure)
    }

    @Test
    fun `details decide grouping both ways, and a season that holds seasons fails alone, and fails an anime turning season-based (ADR 0256)`() = runBlocking {
        var grouping = FetchType.Seasons
        val seasons = mutableListOf(season("/s/3", "Three", 3.0).apply { fetch_type = FetchType.Seasons }, season("/s/2", "Two", 2.0))
        var down = false
        val episodes = listOf(SEpisode.create().apply { url = "/e/1"; name = "Episode 1" })
        val source = ServerSource(
            listing = listOf(anime("/a/1", "Show").apply { fetch_type = FetchType.Seasons }),
            details = { SAnime.create().apply { fetch_type = grouping } },
            seasons = seasons,
            episodesOf = { if (down) throw IOException("down") else episodes },
        )
        val grouped = AniyomiSeriesSource(source, HostServices(ExtensionImages()))
        val show = Series(SeriesId(grouped.key, "/a/1"), "Show")
        val playable = grouped.entries(show, emptyList())
        assertEquals(listOf("/s/2\n/e/1"), playable.entries.map { it.address })
        assertTrue(playable.partial)
        assertFailsWith<UnsupportedEntriesException> { grouped.entries(show, listOf(SeriesEntry("/e/1", "Episode 1"))) }
        down = true
        val retryable = runCatching { grouped.entries(show, emptyList()) }.exceptionOrNull()
        assertTrue(retryable != null && retryable !is UnsupportedEntriesException)

        down = false
        seasons.removeAt(1)
        val refused = assertFailsWith<UnsupportedEntriesException> { grouped.entries(show, emptyList()) }
        assertEquals("Seasons aren't supported yet", refused.message)

        grouping = FetchType.Episodes
        val reopened = grouped.details(grouped.popular(1).series.single())
        assertEquals(listOf("/e/1"), grouped.entries(reopened, emptyList()).entries.map { it.address })
    }

    @Test
    fun `episodes are listed with their numbers, read from the name where the source left none`() = runBlocking {
        val source = ServerSource(
            episodes = listOf(
                SEpisode.create().apply { url = "/e/2"; name = "Episode 2"; episode_number = 2f; date_upload = 1_000L; scanlator = "Subs" },
                SEpisode.create().apply { url = "/e/1"; name = "Show - Episode 1" },
            ),
        )
        val series = AniyomiSeriesSource(source, HostServices(ExtensionImages()))
        val stored = Series(SeriesId(series.key, "/a/3"), "Show")

        assertEquals(
            listOf(SeriesEntry("/e/2", "Episode 2", 2f, "Subs", 1_000L), SeriesEntry("/e/1", "Show - Episode 1", 1f)),
            series.entries(stored, emptyList()).entries,
        )
        series.entries(stored, emptyList())
        assertEquals(1, source.detailsAsked)
    }

    private suspend fun streamsOf(
        source: AnimeHttpSource,
        serverLimitMs: Long = 60_000,
        fatal: (Throwable) -> Unit = {},
        onChallenged: (String) -> Unit = {},
    ): List<MediaStream> {
        val host = HostServices(ExtensionImages(), fatal = fatal, onChallenged = { _, challenged -> onChallenged(challenged) })
        val series = AniyomiSeriesSource(source, host, AniyomiStreams.Limits(serverMs = serverLimitMs))
        return (series.media(SeriesEntry("/episode/1", "Episode 1")) as EntryMedia.Streams).streams
    }

    private suspend fun <T> within(limit: Duration, block: suspend () -> T): T {
        val started = TimeSource.Monotonic.markNow()
        return block().also { assertTrue("Took ${started.elapsedNow()}", started.elapsedNow() < limit) }
    }

    private fun anime(url: String, title: String) = SAnime.create().also {
        it.url = url
        it.title = title
    }

    private fun season(url: String, title: String, number: Double) = anime(url, title).apply { season_number = number }

    private abstract inner class FakeAnimeSource : AnimeHttpSource() {
        override val name = "Fake"
        override val lang = "en"
        override val baseUrl = "https://anime.example"
        override val supportsLatest = false

        override fun headersBuilder() = Headers.Builder().apply { sourceHeaders.forEach { (name, value) -> add(name, value) } }
    }

    private inner class ServerSource(
        private val servers: List<Hoster> = emptyList(),
        private val videos: Map<String, suspend () -> List<Video>> = emptyMap(),
        private val listing: List<SAnime> = emptyList(),
        private val addressOf: suspend (Video) -> String = { it.url },
        private val details: (SAnime) -> SAnime = { SAnime.create() },
        private val episodes: List<SEpisode> = emptyList(),
        private val seasons: List<SAnime> = emptyList(),
        private val episodesOf: suspend (SAnime) -> List<SEpisode> = { episodes },
    ) : FakeAnimeSource() {
        override val id = 7L
        var detailsAsked = 0

        override suspend fun getAnimeDetails(anime: SAnime): SAnime = details(anime).also { detailsAsked++ }

        override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = episodesOf(anime)

        override suspend fun getSeasonList(anime: SAnime): List<SAnime> = seasons

        override suspend fun getPopularAnime(page: Int) = AnimesPage(listing, hasNextPage = false)

        val serversAskedFor = mutableListOf<SEpisode>()

        override suspend fun getHosterList(episode: SEpisode): List<Hoster> = servers.also { serversAskedFor += episode }

        override suspend fun getVideoList(hoster: Hoster): List<Video> = videos.getValue(hoster.hosterName)()

        override fun List<Video>.sortVideos(): List<Video> = sortedByDescending { it.videoTitle == "720p" }

        override suspend fun getVideoUrl(video: Video): String = addressOf(video)
    }

    private inner class SingleCallSource(private val videos: suspend () -> List<Video>) : FakeAnimeSource() {
        override val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { throw IOException("The older call makes no request") }.build()

        @Deprecated("Use the hoster version instead")
        override suspend fun getVideoList(episode: SEpisode): List<Video> = videos()

        override suspend fun getVideoUrl(video: Video): String = "${video.url}.mp4"
    }

    private companion object {
        const val STUCK_MS = 5_000L
        const val VIEWER_EPISODE_WAIT_MS = 60_000L
    }
}
