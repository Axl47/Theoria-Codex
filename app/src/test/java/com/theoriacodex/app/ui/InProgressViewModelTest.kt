package com.theoriacodex.app.ui

import android.app.Application
import com.theoriacodex.app.resume.IN_PROGRESS_WINDOW_MS
import com.theoriacodex.app.series.StoredOnly
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemoryReadingPositionRepository
import com.theoriacodex.data.repository.InMemoryRecentsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.InProgressHiddenStore
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InProgressViewModelTest {
    private val recents = InMemoryRecentsRepository()
    private val positions = InMemoryReadingPositionRepository()
    private val store = InMemoryUiRestoreRepository()
    private val post = testPost(mediaCount = 8)
    private var now = System.currentTimeMillis()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `hide survives a restart until new progress, and Undo restores without touching progress (ADR 0248)`() = runTest {
        recents.recordWatchedPost(post, ViewerStreamSource.SEARCH, null, RecentPostSection.WATCHED, 5)
        read(page = 5)
        val first = owner()
        val item = first.items.value.single()

        first.hide(item)
        assertEquals(0, first.items.value.size)
        first.restore(item)
        assertEquals(1, first.items.value.size)

        first.hide(item)
        read(page = 5)
        val restarted = owner()
        assertEquals(0, restarted.items.value.size)
        assertEquals(1, positions.snapshot().size)

        read(page = 4)
        assertEquals(1, restarted.items.value.size)
        read(page = 5)
        assertEquals(1, restarted.items.value.size)
    }

    @Test
    fun `markers are dropped once their item no longer qualifies (ADR 0248)`() = runTest {
        recents.recordWatchedPost(post, ViewerStreamSource.SEARCH, null, RecentPostSection.WATCHED, 5)
        read(page = 5)
        val first = owner()
        first.hide(first.items.value.single())

        now += IN_PROGRESS_WINDOW_MS + 60_000L
        first.refresh()
        assertEquals(emptyMap<String, String>(), hidden())

        val other = InMemoryUiRestoreRepository().apply { updateInProgressHidden { mapOf("gone" to "1") } }
        val pending = mutableListOf<(Map<String, String>) -> Map<String, String>>()
        owner(object : InProgressHiddenStore by other {
            override suspend fun updateInProgressHidden(transform: (Map<String, String>) -> Map<String, String>) {
                pending += transform
            }
        })
        val meanwhile = mapOf("gone" to "2", "new" to "1")
        assertEquals(meanwhile, pending.single()(meanwhile))
        assertEquals(emptyMap<String, String>(), pending.single()(mapOf("gone" to "1")))
    }

    @Test
    fun `a refresh moves the series cutoff forward (ADR 0248)`() = runTest {
        val cutoffs = mutableListOf<Long>()
        val series = Series(SeriesId(SeriesKind.MANGA.extensionSourceKey(1), "/1"), "Paper Lantern")
        val owner = owner(series = object : SeriesRepository by StoredOnly(StoredSeries(series), emptyList()) {
            override fun observeResumableSeries(since: Long): Flow<List<ResumableSeries>> {
                cutoffs += since
                return flowOf(emptyList())
            }
        })

        val opened = now
        now += 1_000L
        owner.refresh()

        assertEquals(listOf(opened, now).map { it - IN_PROGRESS_WINDOW_MS }, cutoffs)
    }

    private suspend fun hidden() = store.observeInProgressHidden().first()

    private suspend fun read(page: Int) =
        positions.record(ReadingPosition(post.id, RecentPostSection.WATCHED, page, System.currentTimeMillis()))

    private fun TestScope.owner(
        dismissals: InProgressHiddenStore = store,
        series: SeriesRepository? = null,
    ) = InProgressViewModel(recents, positions, series, dismissals, clock = { now }).also {
        it.items.launchIn(backgroundScope + UnconfinedTestDispatcher(testScheduler))
    }
}
