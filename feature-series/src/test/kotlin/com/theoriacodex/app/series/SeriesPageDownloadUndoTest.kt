package com.theoriacodex.app.series

import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.data.repository.DownloadChoice
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.seriesOfflineOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class SeriesPageDownloadUndoTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
    private val entries = listOf("/c/2", "/c/1").mapIndexed { order, address -> StoredSeriesEntry(SeriesEntry(address, address), order, firstSeenAtEpochMs = 1L) }
    private val removals = mutableListOf<DownloadRemoval>()

    @After fun resetMain() = Dispatchers.resetMain()

    @Test fun `a tap on a downloaded chapter deletes nothing until its Undo has passed`() = runTest {
        val (page, store) = downloadedPage()

        page.toggleDownload("/c/1", removals::add)
        advanceUntilIdle()
        assertEquals(setOf("/c/2"), page.state.value.downloads.keys)
        assertEquals(setOf("/c/1", "/c/2"), store.onDevice())

        page.undoRemoval(removals.single())
        advanceUntilIdle()
        assertEquals(setOf("/c/1", "/c/2"), page.state.value.downloads.keys)
        page.commitRemoval(removals.single())
        assertEquals(setOf("/c/1", "/c/2"), store.onDevice())

        page.toggleDownload("/c/1", removals::add)
        page.commitRemoval(removals.last())
        assertEquals(setOf("/c/2"), store.onDevice())
    }

    @Test fun `tapping the chapter again before the Undo has passed keeps its download`() = runTest {
        val (page, store) = downloadedPage()

        page.toggleDownload("/c/1", removals::add)
        advanceUntilIdle()
        page.toggleDownload("/c/1", removals::add)
        page.commitRemoval(removals.single())
        advanceUntilIdle()

        assertEquals(setOf("/c/1", "/c/2"), store.onDevice())
        assertEquals(setOf("/c/1", "/c/2"), page.state.value.downloads.keys)
    }

    @Test fun `Delete downloads waits for its Undo, and choosing to download again calls it off`() = runTest {
        val (page, store) = downloadedPage()

        page.deleteDownloads(season = null, removals::add)
        advanceUntilIdle()
        assertEquals("Deleted 2 downloads", removals.single().label)
        assertEquals(emptySet<String>(), page.state.value.downloads.keys)
        page.download(DownloadChoice.ALL, season = null)
        page.commitRemoval(removals.single())
        advanceUntilIdle()
        assertEquals(setOf("/c/1", "/c/2"), store.onDevice())

        page.deleteDownloads(season = null, removals::add)
        page.commitRemoval(removals.last())
        assertEquals(emptySet<String>(), store.onDevice())
    }

    @Test fun `a chapter still waiting to download is cancelled at once, with nothing to undo`() = runTest {
        val (page, _) = downloadedPage(saved = listOf("/c/2"))
        page.toggleDownload("/c/1", removals::add)
        advanceUntilIdle()
        assertEquals(setOf("/c/1", "/c/2"), page.state.value.downloads.keys)

        page.toggleDownload("/c/1", removals::add)
        advanceUntilIdle()

        assertEquals(setOf("/c/2"), page.state.value.downloads.keys)
        assertEquals(emptyList<DownloadRemoval>(), removals)
    }

    private suspend fun TestScope.downloadedPage(saved: List<String> = listOf("/c/1", "/c/2")): Pair<SeriesPageViewModel, OfflineMediaStore> {
        val io = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(io)
        val store = OfflineMediaStore(folder.newFolder(), io)
        saved.forEach { address ->
            val post = post(address)
            store.save(post, post.media, seriesOfflineOwner(id)) { _, file ->
                file.writeText("bytes")
                null
            }
        }
        val repository = Restored(StoredSeries(Series(id, "Title")), entries)
        val page = SeriesPageViewModel(id, repository, loadSource = { null }, downloads = testDownloads(folder, repository, io, store), ioDispatcher = io)
        backgroundScope.launch { page.state.collect {} }
        advanceUntilIdle()
        return page to store
    }

    private suspend fun OfflineMediaStore.onDevice() = load().availablePostIds.mapTo(HashSet()) { it.sourcePostId }

    private fun post(address: String): Post {
        val page = ImageRef("https://media.test$address.png", null, "image/png")
        return Post(
            id = PostId(id.source, address), preview = page, full = page, media = listOf(page), pageUrl = null, width = null, height = null,
            canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
        )
    }
}
