package com.theoriacodex.app.series

import com.theoriacodex.app.media.isLikelyImageLocation
import com.theoriacodex.app.viewer.ViewerPlaybackProgress
import com.theoriacodex.app.viewer.ViewerPageFraction
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.ViewerStripMark
import com.theoriacodex.app.viewer.decodeViewerPostId
import com.theoriacodex.app.viewer.encodeViewerPostId
import com.theoriacodex.app.viewer.MediaLookupSources
import com.theoriacodex.app.viewer.requiresLazyMediaResolution
import com.theoriacodex.data.repository.HLS_MIME
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.PageFraction
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.chapterPost
import com.theoriacodex.data.repository.seriesOfflineOwner
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeriesReaderTest {
    @After
    fun stopListeningToDiagnostics() {
        Diagnostics.install { _, _, _ -> }
    }

    @get:Rule val folder = TemporaryFolder()

    private val source = SourceKey.parseOrThrow("custom_mihon_2499283573021220255")
    private val id = SeriesId(source, "/manga/a1b2:c3?lang=en")
    private val anime = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/anime/1")
    private val stream = MediaStream("https://video.test/1.m3u8", "1080p")

    @Test fun `a chapter's mark says its number once, from the chapter's own name`() {
        assertEquals(ViewerStripMark("10", "S · Chapter 10"), seriesChapterMark("S", "Chapter 10", 10f))
        assertEquals(ViewerStripMark("0", "S · Chapter 0, Prologue"), seriesChapterMark("S", "Prologue", 0f))
        assertEquals(ViewerStripMark("1", "S · Chapter 1, Chapter 10"), seriesChapterMark("S", "Chapter 10", 1f))
        assertEquals(ViewerStripMark("10.5", "S · Ch. 10.5"), seriesChapterMark("S", "Ch. 10.5", 10.5f))
        assertEquals(ViewerStripMark("8", "Kaiju No. 8 · Chapter 8, The Test"), seriesChapterMark("Kaiju No. 8", "The Test", 8f))
    }

    @Test
    fun chapterAndSeriesAddressesSurviveTheViewersSavedState() {
        val chapter = PostId(source, "/chapter/9f:8e/1?x=a:b")

        assertEquals(chapter, decodeViewerPostId(encodeViewerPostId(chapter)))
        assertEquals(id, seriesIdOf(seriesQueryHash(id)))
        assertNull(seriesIdOf("codex:saved"))
    }

    @Test
    fun `a session reopens each unread chapter where the reader was inside its page (ADR 0192)`() = runTest {
        val entries = listOf(
            StoredSeriesEntry(SeriesEntry("/c3", "Ch. 3"), sourceOrder = 0, firstSeenAtEpochMs = 0, position = 2, length = 9, pageFraction = PageFraction(2, 0.25f)),
            StoredSeriesEntry(SeriesEntry("/c2", "Ch. 2"), sourceOrder = 1, firstSeenAtEpochMs = 0, position = 7, length = 18, pageFraction = PageFraction(7, 0.6f)),
            StoredSeriesEntry(SeriesEntry("/c1", "Ch. 1"), sourceOrder = 2, firstSeenAtEpochMs = 0, read = true, position = 20, length = 20, pageFraction = PageFraction(20, 0.9f)),
        )
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), entries), sources = { emptyList() }))

        val resumed = checkNotNull(reader.session(id, "/c2")).series as ViewerSeries.Reading
        val picked = checkNotNull(reader.session(id, "/c2", pageIndex = 3)).series as ViewerSeries.Reading
        val restored = checkNotNull(reader.session(id, "/c2", pageIndex = 6, sessionId = "restored")).series as ViewerSeries.Reading
        val shared = checkNotNull(reader.session(id, "/c2", pageIndex = 6)).series as ViewerSeries.Reading

        assertEquals(mapOf(PostId(source, "/c3") to ViewerPageFraction(1, 0.25f), PostId(source, "/c2") to ViewerPageFraction(6, 0.6f)), resumed.pageFractions)
        assertEquals(mapOf(PostId(source, "/c3") to ViewerPageFraction(1, 0.25f)), picked.pageFractions)
        assertEquals(resumed.pageFractions, restored.pageFractions)
        assertEquals(picked.pageFractions, shared.pageFractions)
    }

    @Test
    fun aSessionHoldsEveryChapterOldestFirstAndResumesEachWhereItWasLeft() = runTest {
        val entries = listOf(
            StoredSeriesEntry(SeriesEntry("/c3", "Ch. 3"), sourceOrder = 0, firstSeenAtEpochMs = 0),
            StoredSeriesEntry(SeriesEntry("/c2", "Ch. 2", number = 2f), sourceOrder = 1, firstSeenAtEpochMs = 0, position = 7, length = 18),
            StoredSeriesEntry(SeriesEntry("/c1", "Ch. 1"), sourceOrder = 2, firstSeenAtEpochMs = 0, read = true, position = 20, length = 20),
        )
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), entries), sources = { emptyList() }))

        val session = checkNotNull(reader.session(id, "/c2"))
        assertEquals(mapOf(PostId(source, "/c2") to ViewerStripMark("2", "Title · Ch. 2")), session.stripMarks)

        assertEquals(listOf("/c1", "/c2", "/c3"), session.posts.map { it.id.sourcePostId })
        assertEquals(1, session.context.startIndex)
        assertEquals(ViewerStreamSource.SERIES, session.context.streamSource)
        assertEquals("Title · Ch. 2", session.posts[1].title)
        assertTrue(session.posts.all { it.galleryLengthUnknown && it.media.isEmpty() })
        assertEquals(6, session.initialMediaIndices[PostId(source, "/c2")])
        assertEquals(0, session.initialMediaIndices[PostId(source, "/c1")])
        assertNull(reader.session(id, "/missing"))
    }

    @Test
    fun `a session holds one copy of each chapter, the opened one or else a downloaded one, so finishing 2A turns to 4 (ADR 0253)`() = runTest {
        val entries = listOf("/c4" to "A", "/c2b" to "B", "/c2a" to "A", "/c1" to "A").mapIndexed { order, (address, group) ->
            StoredSeriesEntry(SeriesEntry(address, address, number = address[2].digitToInt().toFloat(), translatorGroup = group), sourceOrder = order, firstSeenAtEpochMs = 0)
        }
        val store = store()
        download("/c2b", store)
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), entries), sources = { emptyList() }, store = store))

        assertEquals(listOf("/c1", "/c2a", "/c4"), reader.session(id, "/c2a")?.posts?.map { it.id.sourcePostId })
        assertEquals(listOf("/c1", "/c2b", "/c4"), reader.session(id, "/c1")?.posts?.map { it.id.sourcePostId })
    }

    @Test
    fun aSessionKnowsItsReadingModeWithoutLoadingAnExtension() = runTest {
        val webtoon = StoredSeries(Series(id, "Title", genres = listOf("Long Strip")))
        fun reader(stored: StoredSeries) =
            SeriesReader(dependencies(StoredOnly(stored, listOf(chapter)), sources = { error("No extension may load") }))

        suspend fun mode(stored: StoredSeries) = (reader(stored).session(id, "/c1")?.series as ViewerSeries.Reading).mode
        assertEquals(GalleryReadingMode.VERTICAL, mode(webtoon))
        assertEquals(GalleryReadingMode.LEFT_TO_RIGHT, mode(webtoon.copy(readingMode = GalleryReadingMode.LEFT_TO_RIGHT)))
        val paired = reader(webtoon.copy(pageLayout = PageLayout.SPREAD)).session(id, "/c1")?.series as ViewerSeries.Reading
        assertEquals(PageLayout.SPREAD, paired.pageLayout)
    }

    @Test
    fun `a viewer rebuilt after a pick reads the series' latest choices first, and never another series' choices`() = runTest {
        val stored = StoredSeries(Series(id, "Title"), readingMode = GalleryReadingMode.LEFT_TO_RIGHT)
        val reader = SeriesReader(dependencies(StoredOnly(stored, listOf(chapter)), sources = { error("No extension may load") }))
        val session = checkNotNull(reader.session(id, "/c1"))
        val sessions = MutableStateFlow<ViewerSession?>(session)
        val choices = SeriesViewerChoices(reader, sessions, backgroundScope)
        runCurrent()

        reader.setPageLayout(session, PageLayout.SPREAD)
        reader.setReadingMode(session, GalleryReadingMode.RIGHT_TO_LEFT)
        runCurrent()
        assertEquals(SeriesChoices(session.context.queryHash, GalleryReadingMode.RIGHT_TO_LEFT, PageLayout.SPREAD), choices.latest.first())

        val other = session.copy(context = session.context.copy(queryHash = "series:other"))
        assertEquals(SeriesChoices("series:other", GalleryReadingMode.LEFT_TO_RIGHT, PageLayout.SINGLE), choices.shownFor(other, choices.latest.value))
        choices.close()
    }

    @Test
    fun `a closing series viewer keeps its choices until another stream replaces it`() = runTest {
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), listOf(chapter)), sources = { error("No extension may load") }))
        val session = checkNotNull(reader.session(id, "/c1"))
        val choices = SeriesViewerChoices(reader, MutableStateFlow(session), backgroundScope)
        val search = session.copy(context = session.context.copy(streamSource = ViewerStreamSource.SEARCH))

        assertEquals(session, choices.sessionShown(session))
        assertEquals(session, choices.sessionShown(null))
        assertEquals(null, choices.sessionShown(search))
        assertEquals(null, choices.sessionShown(null))
        choices.close()
    }

    @Test fun `a listing that mixes volumes with chapters claims no gap beside a volume (ADR 0312)`() = runTest {
        val names = listOf(
            "Vol.1" to 1f, "Volume 2 - Extras 5" to 2f, "Vol. 3 Ch. 20" to 20f, "Ch. 21" to 21f, "Ch. 23 (Vol. 4)" to 23f, "🔒 Volume 5" to 5f,
            "Ch. 40" to 40f, "Vol. 42 Cap. 42" to 42f, "Title Tome 6 Extra" to 6.99f, "Ch. 50" to 50f, "Vol. 7-9" to 7.9f, "Ch. 60" to 60f,
        )
        val entries = names.mapIndexed { index, (name, number) ->
            StoredSeriesEntry(SeriesEntry("/e$index", name, number), sourceOrder = names.size - index, firstSeenAtEpochMs = 0)
        }
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), entries), { error("unused") }))

        val chapters = checkNotNull(reader.session(id, "/e0")).series as ViewerSeries.Reading

        val gaps = names.indices.associate { names[it].first to chapters.chapters.getValue(PostId(source, "/e$it")).missingBefore }.filterValues { it.isNotEmpty() }
        assertEquals(mapOf("Ch. 23 (Vol. 4)" to listOf(22..22), "Vol. 42 Cap. 42" to listOf(41..41)), gaps)
    }

    @Test fun `a session names each chapter and the numbers missing before it, not ones the source lists (ADR 0312)`() = runTest {
        fun chapter(number: Int, order: Int, group: String = "a") = StoredSeriesEntry(
            SeriesEntry("/c$number$group", "Ch. $number", number = number.toFloat(), translatorGroup = group), sourceOrder = order, firstSeenAtEpochMs = 0,
        )
        val extra = StoredSeriesEntry(SeriesEntry("/extra", "Extra"), sourceOrder = 1, firstSeenAtEpochMs = 0)
        val entries = listOf(chapter(6, 0), extra, chapter(3, 2), chapter(2, 3, "other"), chapter(2, 4), chapter(1, 5))
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), entries), sources = { emptyList() }))

        val chapters = (reader.session(id, "/c1a")?.series as ViewerSeries.Reading).chapters.values.toList()

        assertEquals(listOf("Ch. 1", "Ch. 2", "Ch. 3", "Extra", "Ch. 6"), chapters.map { it.name })
        assertEquals(listOf(emptyList(), emptyList(), emptyList(), emptyList(), listOf(4..5)), chapters.map { it.missingBefore })
    }

    @Test
    fun aSessionShowsTheLoadableCoverWithoutLoadingAnExtension() = runTest {
        val stored = StoredOnly(StoredSeries(Series(id, "Title", coverUrl = "https://cover.test")), listOf(chapter))
        val reader = SeriesReader(dependencies(stored, { error("No extension may load") }))

        assertEquals("https://cover.test#loadable", reader.session(id, "/c1")?.posts?.single()?.preview?.url)
    }

    @Test
    fun anEntryThatFailsIsLoggedByKindWithoutTheExtensionsMessages() = runTest {
        val logged = mutableListOf<String>()
        Diagnostics.install { _, message, error -> logged += message + error?.message.orEmpty() }
        val failure = SourceAdapterException(
            SourceFailureReason.NETWORK, "Invalid page /chapter/private-title?sig=x", IllegalStateException("private-title"),
        )
        listOf(id, anime).forEach { series ->
            val failing = FakeSeriesSource(series.source) { throw failure }
            val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(series, "Title")), listOf(chapter)), { listOf(failing) }))

            runCatching { reader.resolve(seriesQueryHash(series), PostId(series.source, "/c1")) }
        }

        val kinds = "SourceAdapterException(NETWORK) < IllegalStateException"
        assertEquals(
            listOf("${source.id} chapter pages failed to load: $kinds", "${anime.source.id} episode streams failed to load: $kinds"),
            logged,
        )
    }

    @Test
    fun aChapterIsRecordedOnlyOnceItsPagesShow() = runTest {
        val repository = StoredOnly(StoredSeries(Series(id, "Title")), listOf(chapter))
        val reader = SeriesReader(dependencies(repository, { listOf(onePage(source)) }))
        val session = checkNotNull(reader.session(id, "/c1"))

        reader.recordPageProgress(session, session.posts.single(), 1)
        val resolved = checkNotNull(reader.resolve(session.context.queryHash, session.posts.single().id))
        assertEquals(emptyList<String>(), repository.progress)

        reader.recordPageProgress(session, resolved, 1)
        assertEquals(listOf("/c1 1/1"), repository.progress)
        reader.recordPlaybackProgress(session, resolved, ViewerPlaybackProgress(positionMs = 5_000, durationMs = 10_000))
        assertEquals(listOf("/c1 1/1"), repository.progress)
    }

    @Test
    fun anEpisodeResolvesToItsStreamsAndRecordsItsPlaybackPosition() = runTest {
        val repository = StoredOnly(StoredSeries(Series(anime, "Title")), listOf(chapter))
        val reader = SeriesReader(dependencies(repository, { listOf(FakeSeriesSource(anime.source) { EntryMedia.Streams(listOf(stream)) }) }))
        val session = checkNotNull(reader.session(anime, "/c1"))

        val episode = checkNotNull(reader.resolve(session.context.queryHash, PostId(anime.source, "/c1")))
        assertEquals(listOf(stream), episode.media.single().streams)

        reader.recordPlaybackProgress(session, episode, ViewerPlaybackProgress(positionMs = 0, durationMs = 0))
        reader.recordPlaybackProgress(session, episode, ViewerPlaybackProgress(positionMs = 61_000, durationMs = 1_440_000))
        assertEquals(listOf("/c1 0/null", "/c1 61000/1440000"), repository.progress)
    }

    @Test
    fun anAnimeSessionStartsEachEpisodeWhereItWasLeftAndNeverAtAPage() = runTest {
        val entries = listOf(
            episode(3, 0),
            episode(2, 1, position = 61_000, length = 1_440_000),
            episode(1, 2, position = 1_400_000, length = 1_440_000, read = true),
        )
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(anime, "Title")), entries), { error("No extension may load") }))

        val session = checkNotNull(reader.session(anime, "/e2", pageIndex = 4))

        assertEquals(listOf("/e1", "/e2", "/e3"), session.posts.map { it.id.sourcePostId })
        assertEquals(1, session.context.startIndex)
        val starts = listOf("/e1" to 0L, "/e2" to 61_000L, "/e3" to 0L).associate { (address, ms) -> PostId(anime.source, address) to ms }
        assertEquals(ViewerSeries.Watching(starts, seriesTitle = "Title"), session.series)
        assertEquals(emptyMap<PostId, Int>(), session.initialMediaIndices)
        assertEquals(emptyMap<PostId, ViewerStripMark>(), session.stripMarks)
        assertTrue(session.posts.all { it.mediaCount == 1 && it.media.isEmpty() && requiresLazyMediaResolution(it, MediaLookupSources.None) })
    }

    @Test
    fun anEpisodeIsLookedUpOnceAndThenNeedsNoLookupOfItsOwn() = runTest {
        val episodes = FakeSeriesSource(anime.source) { EntryMedia.Streams(listOf(stream, stream.copy(url = "https://video.test/2.m3u8", label = "720p"))) }
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(anime, "Title")), listOf(episode(1, 0))), { listOf(episodes) }))

        val opened = checkNotNull(reader.resolve(seriesQueryHash(anime), PostId(anime.source, "/e1")))

        assertEquals(1, episodes.asked)
        assertEquals(listOf("1080p", "720p"), opened.media.single().streams.map { it.label })
        assertFalse(requiresLazyMediaResolution(opened, MediaLookupSources.None))
    }

    @Test
    fun mediaOfTheWrongShapeOrWithNothingToPlayIsAFailureTheViewerShows() = runTest {
        val page = ImageRef(url = "https://pages.test/1.jpg", localPath = null, mime = null)
        val cases = listOf(
            Triple(anime, EntryMedia.Pages(listOf(page)), "This extension served the wrong kind of media"),
            Triple(id, EntryMedia.Streams(listOf(stream)), "This extension served the wrong kind of media"),
            Triple(anime, EntryMedia.Streams(listOf(stream.copy(url = " "))), "No stream found for this episode"),
        )
        cases.forEach { (series, media, message) ->
            val stored = StoredOnly(StoredSeries(Series(series, "Title")), listOf(chapter))
            val reader = SeriesReader(dependencies(stored, { listOf(FakeSeriesSource(series.source) { media }) }))

            val failure = runCatching { reader.resolve(seriesQueryHash(series), PostId(series.source, "/c1")) }.exceptionOrNull()

            assertEquals(message, failure?.message)
        }
    }

    @Test
    fun anEpisodeRecordsOnlyPlaybackAndResumesWhereItStoppedUntilItsEnd() = runTest {
        val repository = StoredOnly(StoredSeries(Series(anime, "Title")), listOf(episode(1, 0)))
        val reader = SeriesReader(dependencies(repository, { listOf(FakeSeriesSource(anime.source) { EntryMedia.Streams(listOf(stream)) }) }))
        val session = checkNotNull(reader.session(anime, "/e1"))
        val opened = checkNotNull(reader.resolve(session.context.queryHash, session.posts.single().id))
        suspend fun startsAt() = (reader.session(anime, "/e1")?.series as ViewerSeries.Watching).startPositionsMs.values.single()

        reader.recordPageProgress(session, opened, 1)
        assertEquals(listOf("/e1 0/null"), repository.progress)
        assertFalse(repository.entries(anime).single().read)

        reader.recordPlaybackProgress(session, opened, ViewerPlaybackProgress(positionMs = 61_000, durationMs = 1_440_000))
        assertEquals(61_000L, startsAt())
        assertFalse(repository.entries(anime).single().read)
        reader.recordPlaybackProgress(session, opened, ViewerPlaybackProgress(positionMs = 1_224_000, durationMs = 1_440_000))
        assertTrue(repository.entries(anime).single().read)
        assertEquals(1_224_000L, startsAt())
        reader.recordPlaybackProgress(session, opened, ViewerPlaybackProgress(positionMs = 1_420_000, durationMs = 1_440_000))
        assertEquals(0L, startsAt())
    }

    @Test
    fun resolvingAChapterAgainAsksItsSourceForFreshPages() = runTest {
        val pages = onePage(source)
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), listOf(chapter)), { listOf(pages) }))
        val chapterId = PostId(source, "/c1")

        val first = checkNotNull(reader.resolve(seriesQueryHash(id), chapterId))
        val again = checkNotNull(reader.resolve(seriesQueryHash(id), chapterId))

        assertEquals("https://pages.test/1.jpg", first.media.single().url)
        assertEquals("https://pages.test/2.jpg", again.media.single().url)
    }

    @Test
    fun `an episode opened or reached under its address from before a turnover plays the episode listed now, as the post the Viewer asked for (ADR 0192, 0256)`() = runTest {
        val listed = listOf("2", "1").mapIndexed { order, season ->
            StoredSeriesEntry(SeriesEntry("/s$season\n/e$season", "Episode 1", number = 1f, season = "Season $season"), sourceOrder = order, firstSeenAtEpochMs = 0)
        }
        val turned = object : SeriesRepository by StoredOnly(StoredSeries(Series(anime, "Show")), listed) {
            override suspend fun listedEntry(id: SeriesId, address: String) = listed.firstOrNull { it.entry.address.endsWith(address) }
        }
        val asked = mutableListOf<String>()
        val streams = object : SeriesSource by FakeSeriesSource(anime.source, { error("unused") }) {
            override suspend fun media(entry: SeriesEntry) = EntryMedia.Streams(listOf(stream)).also { asked += entry.address }
        }
        val reader = SeriesReader(dependencies(turned, { listOf(streams) }))

        val session = checkNotNull(reader.session(anime, "/e2"))
        assertEquals("/s2\n/e2", session.posts[session.context.startIndex].id.sourcePostId)

        val old = PostId(anime.source, "/e2")
        assertEquals(old, reader.resolve(seriesQueryHash(anime), old)?.id)
        assertEquals(listOf("/s2\n/e2"), asked)
    }

    @Test
    fun aDownloadedChapterReadsFromItsFilesWithoutItsExtension() = runTest {
        val store = store()
        val stored = StoredOnly(StoredSeries(Series(id, "Title", coverUrl = "https://cover.test")), listOf(chapter))
        val dependencies = dependencies(stored, { error("No extension may load") }, store = store)
        download("/c1")

        val resolved = checkNotNull(SeriesReader(dependencies).resolve(seriesQueryHash(id), PostId(source, "/c1")))

        assertEquals(pagesOf("/c1").map { it.url }, resolved.media.map { File(checkNotNull(it.localPath)).readText() })
        assertTrue(resolved.media.all { isLikelyImageLocation(it.mime, checkNotNull(it.localPath)) })
        assertEquals("https://cover.test#loadable", resolved.preview.url)
        assertEquals(pagesOf("/c1"), store.withoutOfflineLocations(resolved).media)
    }

    @Test
    fun `a downloaded chapter its source no longer lists opens from its files, where the base refused it, and one not downloaded still does not (ADR 0027)`() = runTest {
        val entries = listOf(chapter, StoredSeriesEntry(SeriesEntry("/c2", "Ch. 2"), sourceOrder = 1, firstSeenAtEpochMs = 0))
        val delisted = object : SeriesRepository by StoredOnly(StoredSeries(Series(id, "Title")), entries) {
            override suspend fun listedEntry(id: SeriesId, address: String): StoredSeriesEntry? = null
        }
        download("/c1")
        val reader = SeriesReader(dependencies(delisted, { error("No extension may load") }))

        val resolved = checkNotNull(reader.resolve(seriesQueryHash(id), PostId(source, "/c1")))

        assertEquals(pagesOf("/c1").map { it.url }, resolved.media.map { File(checkNotNull(it.localPath)).readText() })
        val missing = runCatching { reader.resolve(seriesQueryHash(id), PostId(source, "/c2")) }.exceptionOrNull()
        assertEquals("This entry is no longer listed", missing?.message)
    }

    @Test
    fun aSessionPicturesDownloadedChaptersByTheirFirstPageWithoutAnExtension() = runTest {
        val entries = listOf(chapter, StoredSeriesEntry(SeriesEntry("/c2", "Ch. 2", number = 2f), sourceOrder = 1, firstSeenAtEpochMs = 0))
        download("/c1")
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), entries), { error("No extension may load") }))

        val session = checkNotNull(reader.session(id, "/c2"))

        val firstPage = checkNotNull(session.stripMarks[PostId(source, "/c1")]?.image?.localPath)
        assertEquals(pagesOf("/c1").first().url, File(firstPage).readText())
        assertEquals(ViewerStripMark("2", "Title · Ch. 2"), session.stripMarks[PostId(source, "/c2")])
        assertTrue(session.posts.all { it.media.isEmpty() })
    }

    @Test
    fun anOpenReadersStripPicturesAChapterOnceItDownloads() = runTest {
        val store = store()
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(id, "Title")), listOf(chapter)), { error("unused") }, store = store))
        val session = checkNotNull(reader.session(id, "/c1"))
        val seen = mutableListOf<Map<PostId, ViewerStripMark>>()
        val collector = launch { reader.stripMarks(session).collect { seen += it } }
        advanceUntilIdle()
        assertEquals(listOf(emptyMap<PostId, ViewerStripMark>()), seen)

        download("/c1", store)
        advanceUntilIdle()

        val firstPage = checkNotNull(seen.last()[PostId(source, "/c1")]?.image?.localPath)
        assertEquals(pagesOf("/c1").first().url, File(firstPage).readText())
        collector.cancel()
    }

    @Test
    fun chaptersThatOpenOnTheSamePageArePicturedByTheirSecond() = runTest {
        val store = store()
        download("/c1", store)
        val twoPages = object : SeriesSource by onePage(source) {
            override suspend fun media(entry: SeriesEntry): EntryMedia = EntryMedia.Pages(pagesOf(entry.address))
        }
        val entries = listOf(chapter, StoredSeriesEntry(SeriesEntry("/c2", "Ch. 2"), sourceOrder = 1, firstSeenAtEpochMs = 0))
        val repository = StoredOnly(StoredSeries(Series(id, "Title")), entries)
        val credits = ChapterPictures(repository) { _, page -> address(page).let { if (it.endsWith("/0")) 1L else it.hashCode().toLong() } }
        val reader = SeriesReader(dependencies(repository, { listOf(twoPages) }, store = store, pictures = credits))
        val session = checkNotNull(reader.session(id, "/c2"))
        val seen = mutableListOf<Map<PostId, ViewerStripMark>>()
        val collector = launch { reader.stripMarks(session).collect { seen += it } }
        fun pictured() = seen.last().mapValues { (_, mark) -> mark.image?.let(::address) to mark.page }
        advanceUntilIdle()
        assertEquals(mapOf(PostId(source, "/c1") to (pagesOf("/c1")[0].url to 0)), pictured())

        val loaded = checkNotNull(reader.resolve(session.context.queryHash, PostId(source, "/c2")))
        advanceUntilIdle()
        assertEquals(mapOf(PostId(source, "/c1") to (pagesOf("/c1")[0].url to 0)), pictured())
        reader.recordPageProgress(session, loaded, 1)
        advanceUntilIdle()

        assertEquals(mapOf(PostId(source, "/c1") to (pagesOf("/c1")[1].url to 1), PostId(source, "/c2") to (null to 1)), pictured())
        collector.cancel()

        val restarted = checkNotNull(SeriesReader(dependencies(repository, { listOf(twoPages) }, store = store)).session(id, "/c2"))
        val opening = restarted.stripMarks.mapValues { (_, mark) -> mark.image?.let(::address) to mark.page }
        assertEquals(mapOf(PostId(source, "/c1") to (pagesOf("/c1")[1].url to 1), PostId(source, "/c2") to (null to 1)), opening)
    }

    private fun address(page: ImageRef) = page.url ?: File(checkNotNull(page.localPath)).readText()

    @Test
    fun deleteAfterReadingWaitsForTheLastReaderToClose() = runTest {
        val reader = readerOverDownloadedChapters(deleteAfterReading = true)
        reader.opened()
        reader.opened()

        reader.closed()
        advanceUntilIdle()
        assertEquals(listOf("/c1", "/c2", "/c3"), onDevice())
        reader.closed()
        advanceUntilIdle()
        assertEquals(listOf("/c2", "/c3"), onDevice())
    }

    @Test
    fun aReaderOpenedBeforeDeleteAfterReadingRunsKeepsItsChapters() = runTest {
        val reader = readerOverDownloadedChapters(deleteAfterReading = true)
        reader.opened()
        reader.closed()
        reader.opened()
        advanceUntilIdle()
        assertEquals(listOf("/c1", "/c2", "/c3"), onDevice())
    }

    @Test
    fun aDownloadedEpisodeOpensAsItsLocalStreamWithSubtitlesWhileItsExtensionIsGoneWhereTheBaseServedItAsPages_adr_0255() = runTest {
        val video = ImageRef(url = null, localPath = null, mime = "video/mp4", label = "1080p")
        val subtitle = ImageRef(url = null, localPath = null, mime = "text/vtt", label = "English")
        val media = listOf(video, subtitle)
        store().save(downloadedEpisodePostOf(media), media, seriesOfflineOwner(anime)) { ref, file -> file.writeText("bytes"); ref.mime }
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(anime, "Title")), listOf(episode(1, 0))), { error("No extension may load") }))

        val opened = checkNotNull(reader.resolve(seriesQueryHash(anime), PostId(anime.source, "/e1")))
        val offline = opened.media.single().streams.single()

        assertTrue(offline.url.endsWith("0.mp4"))
        assertEquals("1080p", offline.label)
        assertEquals(emptyMap<String, String>(), offline.headers)
        assertEquals(listOf("English"), offline.subtitles.map { it.label })
        assertTrue(offline.subtitles.single().url.endsWith("1.vtt"))
    }

    @Test
    fun aDownloadedEpisodeOpensWithItsExtraAudioTracksWhileItsExtensionIsGone_adr_0298() = runTest {
        fun saved(mime: String, label: String? = null) = ImageRef(url = null, localPath = null, mime = mime, label = label)
        val media = listOf(saved("video/mp4", "1080p"), saved(HLS_MIME, "English"), saved("video/mp2t"), saved("audio/mp4", "Audio 2"), saved("text/vtt", "English"))
        store().save(downloadedEpisodePostOf(media), media, seriesOfflineOwner(anime)) { ref, file -> file.writeText("bytes"); ref.mime }
        val reader = SeriesReader(dependencies(StoredOnly(StoredSeries(Series(anime, "Title")), listOf(episode(1, 0))), { error("No extension may load") }))

        val offline = checkNotNull(reader.resolve(seriesQueryHash(anime), PostId(anime.source, "/e1"))).media.single().streams.single()

        assertEquals(listOf("English" to "1.m3u8", "Audio 2" to "3.m4a"), offline.audioTracks.map { it.label to it.url.substringAfterLast('/') })
        assertEquals(listOf("4.vtt"), offline.subtitles.map { it.url.substringAfterLast('/') })
    }

    private fun downloadedEpisodePostOf(media: List<ImageRef>) =
        chapterPost(Series(anime, "Title"), SeriesEntry("/e1", "Ep. 1"), null, media)

    @Test
    fun withDeleteAfterReadingOffClosingKeepsReadChapters() = runTest {
        val reader = readerOverDownloadedChapters(deleteAfterReading = false)
        reader.opened()
        reader.closed()
        advanceUntilIdle()
        assertEquals(listOf("/c1", "/c2", "/c3"), onDevice())
    }

    private suspend fun TestScope.readerOverDownloadedChapters(deleteAfterReading: Boolean): SeriesReader {
        val entries = (3 downTo 1).mapIndexed { order, number ->
            StoredSeriesEntry(SeriesEntry("/c$number", "Ch. $number"), sourceOrder = order, firstSeenAtEpochMs = 0, read = number != 2)
        }
        listOf("/c1", "/c2", "/c3").forEach { download(it) }
        val stored = StoredSeries(Series(id, "Title"), lastOpenedEntry = "/c3")
        return SeriesReader(dependencies(StoredOnly(stored, entries), { error("unused") }, deleteAfterReading))
    }

    private suspend fun TestScope.onDevice() =
        store().load().postsByOwner[seriesOfflineOwner(id)].orEmpty().map { it.sourcePostId }.sorted()

    private fun TestScope.store() = OfflineMediaStore(folder.root.resolve("downloads"), StandardTestDispatcher(testScheduler))

    private fun pagesOf(address: String) = List(2) { ImageRef(url = "https://pages.test$address/$it", localPath = null, mime = null) }

    private suspend fun TestScope.download(address: String, store: OfflineMediaStore = store()) {
        val pages = pagesOf(address)
        val post = chapterPost(Series(id, "Title"), SeriesEntry(address, address), null, pages)
        store.save(post, pages, seriesOfflineOwner(id)) { page, file ->
            file.writeText(checkNotNull(page.url))
            "image/png"
        }
    }

    private fun TestScope.dependencies(
        repository: SeriesRepository,
        sources: suspend () -> List<SeriesSource>,
        deleteAfterReading: Boolean = false,
        store: OfflineMediaStore = store(),
        pictures: ChapterPictures = ChapterPictures(repository),
    ) = seriesDependencies(folder.root, repository, sources, deleteAfterReading, store, pictures)

    private fun onePage(key: SourceKey) =
        FakeSeriesSource(key) { asked -> EntryMedia.Pages(listOf(ImageRef(url = "https://pages.test/$asked.jpg", localPath = null, mime = null))) }

    private fun episode(number: Int, order: Int, position: Long = 0, length: Long? = null, read: Boolean = false) = StoredSeriesEntry(
        SeriesEntry("/e$number", "Ep. $number"), sourceOrder = order, firstSeenAtEpochMs = 0, read = read, position = position, length = length,
    )

    private val chapter = StoredSeriesEntry(SeriesEntry("/c1", "Ch. 1"), sourceOrder = 0, firstSeenAtEpochMs = 0)
}
