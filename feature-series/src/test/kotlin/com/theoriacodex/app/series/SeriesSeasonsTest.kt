package com.theoriacodex.app.series

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.data.repository.DownloadChoice
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesSeasonsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val id = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/a/1")
    private val laterFirst = episode("/s/2\n/e/1", "Season 2", order = 0)
    private val second = episode("/s/1\n/e/2", "Season 1", order = 1, number = 2f)
    private val first = episode("/s/1\n/e/1", "Season 1", order = 2, read = true)
    private val repository = Restored(StoredSeries(Series(id, "Show"), followed = true, lastOpenedEntry = first.entry.address), listOf(laterFirst, second, first))

    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun `a season-based anime shows one season at a time, opening on the season to continue, and keeps the choice (ADR 0256)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val saved = SavedStateHandle()
        val page = page(saved)
        val collecting = launch { page.state.collect {} }
        advanceUntilIdle()

        assertEquals(listOf("Season 2", "Season 1"), page.state.value.seasons.titles)
        assertEquals(listOf(second, first).addresses(), page.state.value.visibleEntries.addresses())
        page.setChapterFilter(ChapterFilter.UNREAD)
        advanceUntilIdle()
        assertEquals(listOf(second).addresses(), page.state.value.visibleEntries.addresses())

        page.setChapterFilter(ChapterFilter.ALL)
        page.selectSeason("Season 2")
        advanceUntilIdle()
        assertEquals(listOf(laterFirst).addresses(), page.state.value.visibleEntries.addresses())
        collecting.cancel()

        assertEquals("Season 2", selectedIn(page(saved)))
        saved["season"] = "Gone"
        assertEquals("Season 1", selectedIn(page(saved)))
    }

    @Test
    fun `the download menu downloads and deletes only the season on screen (ADR 0256)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val downloads = testDownloads(folder, repository, StandardTestDispatcher(testScheduler))
        val page = page(SavedStateHandle(), downloads)
        val collecting = launch { page.state.collect {} }
        advanceUntilIdle()

        page.download(DownloadChoice.ALL, page.state.value.seasons.addresses)
        advanceUntilIdle()
        assertEquals(listOf(second, first).addresses().toSet(), downloads.states(id).first().keys)

        page.selectSeason("Season 2")
        advanceUntilIdle()
        page.download(DownloadChoice.ALL, page.state.value.seasons.addresses)
        advanceUntilIdle()
        page.selectSeason("Season 1")
        advanceUntilIdle()
        deleteNow(page, page.state.value.seasons.addresses)
        advanceUntilIdle()
        assertEquals(setOf(laterFirst.entry.address), downloads.states(id).first().keys)
        collecting.cancel()
    }

    @Test
    fun `with one season left, Delete downloads keeps the copies of a season the source no longer lists (ADR 0256)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val gone = episode("/s/1\n/e/1", "Season 1", order = -1)
        val listed = episode("/s/2\n/e/1", "Season 2", order = 0)
        val repository = Restored(StoredSeries(Series(id, "Show"), followed = true), listOf(listed, gone))
        val downloads = testDownloads(folder, repository, StandardTestDispatcher(testScheduler))
        downloads.download(id, listOf(gone, listed).addresses())
        val page = page(SavedStateHandle(), downloads, repository)
        val collecting = launch { page.state.collect {} }
        advanceUntilIdle()

        assertEquals(listOf("Season 2"), page.state.value.seasons.titles)
        deleteNow(page, page.state.value.seasons.addresses)
        advanceUntilIdle()
        assertEquals(setOf(gone.entry.address), downloads.states(id).first().keys)
        collecting.cancel()
    }

    @Test
    fun `Next unwatched in a season that Continue is not in starts at that season's first unwatched episode (ADR 0256)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val earlier = listOf(1, 2, 3).map { number -> episode("/s/1\n/e/$number", "Season 1", order = 5 - number, number = number.toFloat(), position = if (number == 3) 30 else 0) }
        val watching = episode("/s/2\n/e/1", "Season 2", order = 0, position = 10)
        val repository = Restored(StoredSeries(Series(id, "Show"), followed = true, lastOpenedEntry = watching.entry.address), listOf(watching) + earlier.reversed())
        val downloads = testDownloads(folder, repository, StandardTestDispatcher(testScheduler))
        val page = page(SavedStateHandle(), downloads, repository)
        val collecting = launch { page.state.collect {} }
        advanceUntilIdle()

        page.selectSeason("Season 1")
        advanceUntilIdle()
        page.download(DownloadChoice.NEXT_UNREAD, page.state.value.seasons.addresses)
        advanceUntilIdle()
        assertEquals(earlier.addresses().toSet(), downloads.states(id).first().keys)
        collecting.cancel()
    }

    @Test
    fun `Next unwatched in the season Continue is in starts at Continue, not at an episode started earlier (ADR 0256)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val finale = episode("/s/1\n/e/3", "Season 1", order = 6, number = 3f, read = true)
        val later = (1..6).map { number -> episode("/s/2\n/e/$number", "Season 2", order = 6 - number, number = number.toFloat(), position = if (number == 4) 30 else 0) }
        val repository = Restored(StoredSeries(Series(id, "Show"), followed = true, lastOpenedEntry = finale.entry.address), later.reversed() + finale)
        val downloads = testDownloads(folder, repository, StandardTestDispatcher(testScheduler))
        val page = page(SavedStateHandle(), downloads, repository)
        val collecting = launch { page.state.collect {} }
        advanceUntilIdle()

        page.selectSeason("Season 2")
        advanceUntilIdle()
        page.download(DownloadChoice.NEXT_UNREAD, page.state.value.seasons.addresses)
        advanceUntilIdle()
        assertEquals(later.take(5).addresses().toSet(), downloads.states(id).first().keys)
        collecting.cancel()
    }

    @Test
    fun `a delete acts on the season its menu showed even if the selection changes before the tap (ADR 0256)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val downloads = testDownloads(folder, repository, StandardTestDispatcher(testScheduler))
        downloads.download(id, listOf(laterFirst, second, first).addresses())
        val page = page(SavedStateHandle(), downloads)
        val collecting = launch { page.state.collect {} }
        advanceUntilIdle()

        val shown = page.state.value.seasons.addresses
        page.selectSeason("Season 2")
        advanceUntilIdle()
        deleteNow(page, shown)
        advanceUntilIdle()
        assertEquals(setOf(laterFirst.entry.address), downloads.states(id).first().keys)
        collecting.cancel()
    }

    private fun TestScope.deleteNow(page: SeriesPageViewModel, season: Set<String>?) =
        page.deleteDownloads(season) { removal -> launch { page.commitRemoval(removal) } }

    private fun TestScope.page(saved: SavedStateHandle, downloads: SeriesDownloads? = null, repository: Restored = this@SeriesSeasonsTest.repository) =
        SeriesPageViewModel(id, repository, loadSource = { null }, downloads = downloads, ioDispatcher = StandardTestDispatcher(testScheduler), savedState = saved)

    private fun TestScope.selectedIn(page: SeriesPageViewModel): String? {
        val collecting = backgroundScope.launch { page.state.collect {} }
        testScheduler.advanceUntilIdle()
        return page.state.value.seasons.selected.also { collecting.cancel() }
    }

    private fun List<StoredSeriesEntry>.addresses() = map { it.entry.address }

    private fun episode(address: String, season: String, order: Int, number: Float = 1f, read: Boolean = false, position: Long = 0) =
        StoredSeriesEntry(SeriesEntry(address, "Episode ${number.toInt()}", number, season = season), sourceOrder = order, firstSeenAtEpochMs = 1L, read = read, position = position)
}
