package com.theoriacodex.app.series

import com.theoriacodex.app.viewer.SeriesShareSpot
import com.theoriacodex.app.viewer.ViewerPlaybackProgress
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.links.TheoriaShareLink
import com.theoriacodex.domain.links.TheoriaShareLinkParse
import com.theoriacodex.domain.links.TheoriaShareLinks
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeriesShareTest {
    @get:Rule val folder = TemporaryFolder()

    private val manga = SeriesId(SourceKey.parseOrThrow("custom_mihon_2499283573021220255"), "/manga/1")
    private val anime = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/anime/1")

    @Test fun `a peek session is named apart from a tracked one and both name the series (ADR 0240)`() {
        val tracked = seriesQueryHash(manga)
        val peek = seriesQueryHash(manga, trackProgress = false)

        assertTrue(peek.startsWith("series-peek:"))
        assertEquals(manga, seriesIdOf(tracked))
        assertEquals(manga, seriesIdOf(peek))
        assertFalse(isSeriesPeekQueryHash(tracked))
        assertTrue(isSeriesPeekQueryHash(peek))
        assertFalse(isSeriesPeekQueryHash(null))
    }

    @Test fun `a link into a started manga opens at its page without touching progress (ADR 0240)`() = runTest {
        val entries = listOf(entry("/c2", 0), entry("/c1", 1, position = 3, length = 9))
        val repository = StoredOnly(StoredSeries(Series(manga, "Title"), lastOpenedEntry = "/c1"), entries)
        val reader = reader(repository)

        val session = checkNotNull(reader.session(manga, "/c2", pageIndex = 4, peekIfStarted = true))
        reader.recordPageProgress(session, session.posts[1].copy(media = listOf(page)), 5)
        advanceUntilIdle()

        assertTrue(isSeriesPeekQueryHash(session.context.queryHash))
        assertEquals(4, session.initialMediaIndices[PostId(manga.source, "/c2")])
        assertUntouched(repository, manga, entries, "/c1")
    }

    @Test fun `a link into a started anime plays without touching progress (ADR 0240)`() = runTest {
        val entries = listOf(entry("/e2", 0), entry("/e1", 1, position = 1_000_000, length = 1_440_000, read = true))
        val repository = StoredOnly(StoredSeries(Series(anime, "Title"), lastOpenedEntry = "/e1"), entries)
        val reader = reader(repository)

        val session = checkNotNull(reader.session(anime, "/e2", peekIfStarted = true))
        reader.recordPlaybackProgress(session, session.posts[1], ViewerPlaybackProgress(positionMs = 600_000, durationMs = 1_440_000))
        reader.recordPageProgress(session, session.posts[1], 1)

        assertUntouched(repository, anime, entries, "/e1")
    }

    @Test fun `a link into an unstarted series tracks progress as usual (ADR 0240)`() = runTest {
        val repository = StoredOnly(StoredSeries(Series(anime, "Title")), listOf(entry("/e1", 0)))
        val reader = reader(repository)

        val session = checkNotNull(reader.session(anime, "/e1", peekIfStarted = true))
        reader.recordPlaybackProgress(session, session.posts.single(), ViewerPlaybackProgress(positionMs = 61_000, durationMs = 1_440_000))

        assertFalse(isSeriesPeekQueryHash(session.context.queryHash))
        assertEquals(listOf("/e1 61000/1440000"), repository.progress)
    }

    @Test fun `a restored peek session stays untracked even when the series is unstarted (ADR 0240)`() = runTest {
        val repository = StoredOnly(StoredSeries(Series(anime, "Title")), listOf(entry("/e1", 0)))
        val reader = reader(repository)

        val session = checkNotNull(reader.session(anime, "/e1", forcePeek = true))
        reader.recordPlaybackProgress(session, session.posts.single(), ViewerPlaybackProgress(positionMs = 61_000, durationMs = 1_440_000))

        assertTrue(isSeriesPeekQueryHash(session.context.queryHash))
        assertEquals(emptyList<String>(), repository.progress)
    }

    @Test fun `an anime opened at its very start counts as started, so a link into it peeks (ADR 0240)`() = runTest {
        val repository = StoredOnly(StoredSeries(Series(anime, "Title"), lastOpenedEntry = "/e1"), listOf(entry("/e2", 0), entry("/e1", 1)))

        val session = checkNotNull(reader(repository).session(anime, "/e2", peekIfStarted = true))

        assertTrue(isSeriesPeekQueryHash(session.context.queryHash))
    }

    @Test fun `a shared timestamp, zero included, is passed through as an explicit start (ADR 0240)`() = runTest {
        val entries = listOf(entry("/e2", 0), entry("/e1", 1, position = 600_000, length = 1_440_000))
        val reader = reader(StoredOnly(StoredSeries(Series(anime, "Title")), entries))
        suspend fun watching(address: String, startMs: Long?) = reader.session(anime, address, startPositionMs = startMs)?.series as ViewerSeries.Watching
        val e1 = PostId(anime.source, "/e1")

        assertEquals(1_430_000L, watching("/e1", 1_430_000).startPositionsMs[e1])
        assertEquals(setOf(e1), watching("/e1", 1_430_000).explicitStartPosts)
        assertEquals(0L, watching("/e1", 0).startPositionsMs[e1])
        assertEquals(setOf(e1), watching("/e1", 0).explicitStartPosts)
        assertEquals(600_000L, watching("/e1", null).startPositionsMs[e1])
        assertEquals(emptySet<PostId>(), watching("/e1", null).explicitStartPosts)
    }

    @Test fun `a restored tracked episode resumes by the ordinary rule while shared and peek starts stay explicit (ADR 0240)`() = runTest {
        val reader = reader(StoredOnly(StoredSeries(Series(anime, "Title")), listOf(entry("/e1", 0, position = 1_440_000, length = 1_440_000))))
        suspend fun watching(sessionId: String?, forcePeek: Boolean = false) =
            reader.session(anime, "/e1", sessionId = sessionId, startPositionMs = 1_440_000, forcePeek = forcePeek)?.series as ViewerSeries.Watching
        val e1 = PostId(anime.source, "/e1")

        assertEquals(1_440_000L, watching("restored").startPositionsMs[e1])
        assertEquals(emptySet<PostId>(), watching("restored").explicitStartPosts)
        assertEquals(setOf(e1), watching(null).explicitStartPosts)
        assertEquals(setOf(e1), watching("restored", forcePeek = true).explicitStartPosts)
    }

    @Test fun `a link matched only by entry number starts that entry from its beginning (ADR 0240)`() {
        val focus = SharedEntryFocus(entryAddress = "/old", entryNumber = 3f, page = 5, positionSeconds = 90)

        assertEquals(SharedStart(pageIndex = 4, positionMs = 90_000L), sharedStart(focus, "/old"))
        assertEquals(SharedStart(pageIndex = 0, positionMs = 0L), sharedStart(focus, "/new"))
        assertEquals(SharedStart(pageIndex = 0, positionMs = 0L), sharedStart(SharedEntryFocus(entryNumber = 3f), "/new"))
        assertEquals(SharedStart(pageIndex = null, positionMs = null), sharedStart(SharedEntryFocus(entryAddress = "/old"), "/old"))
    }

    @Test fun `a link into the second of two seasons' Episode 1 opens that episode at its timestamp (ADR 0240)`() {
        val second = SeriesEntry("/s2\n/e1", "Episode 1", number = 1f)
        val entries = listOf(entry("/s1\n/e1", 0).copy(entry = SeriesEntry("/s1\n/e1", "Episode 1", number = 1f)), entry(second.address, 1).copy(entry = second))

        val focus = checkNotNull((parsed(seriesShare(Series(anime, "Title"), entry = second, spot = SeriesShareSpot.Position(90_000))?.url) as TheoriaShareLink.Series).focus())

        assertEquals(second, matchSharedEntry(entries, focus)?.entry)
        assertEquals(SharedStart(pageIndex = null, positionMs = 90_000L), sharedStart(focus, second.address))
    }

    @Test fun `an incoming link never overwrites a stored series and stores an unseen one unfollowed by title (ADR 0240)`() = runTest {
        val stored = Series(manga, "Stored", coverUrl = "https://cover.test", author = "A", genres = listOf("Drama"))
        val known = Recording(StoredOnly(StoredSeries(stored, followed = true), emptyList()))
        val unseen = Recording(StoredOnly(StoredSeries(Series(anime, "Other")), emptyList()))
        val shared = SeriesId(manga.source, "/manga/2")

        assertEquals(manga, known.rememberShared(TheoriaShareLink.Series(manga.source, manga.address, "Renamed")))
        assertEquals(shared, unseen.rememberShared(TheoriaShareLink.Series(shared.source, shared.address, "Shared title")))

        assertEquals(emptyList<Series>(), known.stored)
        assertEquals(listOf(Series(shared, "Shared title")), unseen.stored)
    }

    @Test fun `shared links round-trip through the parser (ADR 0240)`() {
        val series = Series(anime, "Title")
        val episode = SeriesEntry("/e3", "Ep. 3", number = 3f)
        val chapter = SeriesEntry("/c7", "Ch. 7", number = 7.5f)
        val repo = ExtensionRepo("https://repo.test/index.min.json", "Repo", "key")

        assertEquals(
            TheoriaShareLink.Series(anime.source, anime.address, "Title", "/e3", 3f, positionSeconds = 95, webUrl = "https://site.test/a"),
            parsed(seriesShare(series, "https://site.test/a", episode, SeriesShareSpot.Position(95_500))?.url),
        )
        assertEquals(
            TheoriaShareLink.Series(manga.source, manga.address, "Manga", "/c7", 7.5f, page = 4),
            parsed(seriesShare(Series(manga, "Manga"), manga.address, chapter, SeriesShareSpot.Page(4))?.url),
        )
        assertEquals(TheoriaShareLink.Series(anime.source, anime.address, "Title"), parsed(seriesShare(series)?.url))
        assertEquals(TheoriaShareLink.ExtensionRepo("https://repo.test"), parsed(shareExtensionRepoLink(repo)))
        assertNull(shareExtensionRepoLink(ExtensionRepo("http://repo.test/index.min.json", "Repo", "key")))
    }

    @Test fun `a share reads as a label over its link and survives titles and addresses the link cannot carry (ADR 0240)`() {
        val episode = SeriesEntry("/e5", "Ep. 5", number = 5f)

        assertEquals("Frieren · Episode 5 · 14:22", seriesShare(Series(anime, " Frieren\n"), null, episode, SeriesShareSpot.Position(862_000))?.label)
        assertEquals("Series", seriesShare(Series(anime, " "))?.label)
        assertEquals(TheoriaShareLink.Series(anime.source, anime.address, "x".repeat(512)), parsed(seriesShare(Series(anime, "x".repeat(600)))?.url))
        assertEquals(
            TheoriaShareLink.Series(anime.source, anime.address, "Title", entryNumber = 5f),
            parsed(seriesShare(Series(anime, "Title"), entry = SeriesEntry("/e/" + "x".repeat(2048), "Ep. 5", number = 5f))?.url),
        )
        val unsafe = Series(SeriesId(anime.source, "//evil.test/a"), "Title")
        assertEquals("https://site.test/a", seriesShare(unsafe, "https://site.test/a")?.url)
        assertNull(seriesShare(unsafe))
    }

    private fun parsed(link: String?) = (TheoriaShareLinks.parse(checkNotNull(link)) as TheoriaShareLinkParse.Matched).link

    private suspend fun assertUntouched(repository: StoredOnly, id: SeriesId, entries: List<StoredSeriesEntry>, lastOpened: String) {
        assertEquals(emptyList<String>(), repository.progress)
        assertEquals(entries, repository.entries(id))
        assertEquals(lastOpened, repository.series(id)?.lastOpenedEntry)
    }

    private fun TestScope.reader(repository: SeriesRepository) =
        SeriesReader(seriesDependencies(folder.root, repository, { error("No extension may load") }))

    private fun entry(address: String, order: Int, position: Long = 0, length: Long? = null, read: Boolean = false) =
        StoredSeriesEntry(SeriesEntry(address, address), sourceOrder = order, firstSeenAtEpochMs = 0, read = read, position = position, length = length)

    private val page = ImageRef(url = "https://pages.test/1.jpg", localPath = null, mime = null)

    private class Recording(private val inner: StoredOnly) : SeriesRepository by inner {
        val stored = mutableListOf<Series>()

        override suspend fun storeIfAbsent(series: Series): Boolean = inner.storeIfAbsent(series).also { if (it) stored += series }
    }
}
