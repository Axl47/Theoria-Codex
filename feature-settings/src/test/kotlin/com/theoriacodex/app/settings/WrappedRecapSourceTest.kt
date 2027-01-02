package com.theoriacodex.app.settings

import com.theoriacodex.app.statistics.AppUsageTracker
import com.theoriacodex.app.statistics.WrappedSlide
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.DailyActivity
import com.theoriacodex.data.repository.DailyUsageDuration
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemoryLikesRepository
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedRecapSourceTest {
    private val clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)
    private val statistics = InMemoryStatisticsRepository(clock = clock)
    private val codices = InMemoryCodexRepository()
    private val likes = InMemoryLikesRepository()
    private val mainCodex = ProfileLibraryIds.codex(MAIN.profileId, "art")
    private val altCodex = ProfileLibraryIds.codex(ALT.profileId, "alt")
    private val thisYear = testPost(SourceKey.GELBOORU, "this-year")
    private val lastYear = testPost(SourceKey.GELBOORU, "last-year")
    private val altPost = testPost(SourceKey.PIXIV, "alt")

    @Test
    fun `the recap snapshot adds live usage only for its own profile and year`() = runTest {
        seed()
        val tracker = tracker(MAIN.profileId)
        val source = source(tracker)

        val main2026 = source.loadRecapSnapshot(MAIN, isPrimaryProfile = true, year = 2026, zoneId = ZoneOffset.UTC)
        val main2025 = source.loadRecapSnapshot(MAIN, isPrimaryProfile = true, year = 2025, zoneId = ZoneOffset.UTC)
        val alt2026 = source.loadRecapSnapshot(ALT, isPrimaryProfile = false, year = 2026, zoneId = ZoneOffset.UTC)

        assertEquals(65_000L, main2026.time()?.activity?.totalForegroundMs)
        assertEquals(7_000L, main2025.time()?.activity?.totalForegroundMs)
        assertEquals(1_000L, alt2026.time()?.activity?.totalForegroundMs)
        assertEquals(1, main2026.slides.filterIsInstance<WrappedSlide.Summary>().single().savedPostCount)
        tracker.close()
    }

    @Test
    fun `a year share holds only that year and each profile's own saves (ADR 0242)`() = runTest {
        seed()
        val tracker = tracker(MAIN.profileId)

        val bundle = source(tracker).loadYearShareBundle(2026, listOf(MAIN, ALT), ZoneOffset.UTC)

        val main = bundle.profiles.single { it.profileId == MAIN.profileId }
        val alt = bundle.profiles.single { it.profileId == ALT.profileId }
        assertEquals(setOf(thisYear.id), main.overall.savedPostIds)
        assertEquals(65_000L, main.overall.activity.totalForegroundMs)
        assertEquals(setOf(altPost.id), alt.overall.savedPostIds)
        assertTrue(main.codices.any { it.codexId == mainCodex })
        assertEquals(listOf(thisYear.id), bundle.recapInputs.getValue(MAIN.profileId).codexItems.map(CodexItem::postId))
        assertEquals(setOf(thisYear.id), bundle.recapInputs.getValue(MAIN.profileId).postsById.keys)
        assertEquals(listOf(altPost.id), bundle.recapInputs.getValue(ALT.profileId).codexItems.map(CodexItem::postId))
        tracker.close()
    }

    @Test
    fun `entry years join stats, saves and likes and the featured year gets a preview`() = runTest {
        seed()
        val tracker = tracker(MAIN.profileId)

        val state = source(tracker).observeEntryState(flowOf(MAIN), flowOf(MAIN.profileId), ZoneOffset.UTC) { LocalDate.of(2026, 12, 10) }
            .first { it.availableYears.isNotEmpty() }

        assertEquals(listOf(2026, 2025), state.availableYears)
        assertEquals(2026, state.preview?.year)
        assertEquals("1m in app · 1 saved", state.preview?.subtitle)
        assertEquals(listOf(thisYear), state.preview?.coverPosts)
        tracker.close()
    }

    @Test
    fun `saving an already saved post into a second Codex refreshes the entry years`() = runTest {
        seed()
        val second = ProfileLibraryIds.codex(MAIN.profileId, "more")
        codices.ensureCodex(second, "More")
        val tracker = tracker(MAIN.profileId)
        val seen = mutableListOf<WrappedStatsEntryState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source(tracker).observeEntryState(flowOf(MAIN), flowOf(MAIN.profileId), ZoneOffset.UTC) { LocalDate.of(2026, 6, 10) }
                .collect { seen += it }
        }
        runCurrent()
        assertEquals(listOf(2026, 2025), seen.last().availableYears)

        codices.restoreItems(listOf(CodexItem(second, lastYear.id, at(2024, 3))), listOf(lastYear))
        runCurrent()

        assertEquals(listOf(2026, 2025, 2024), seen.last().availableYears)
        assertEquals(MAIN.profileId, seen.last().profileId)
        tracker.close()
    }

    @Test
    fun `series read timestamp changes add and remove a series-only year on the primary profile`() = runTest {
        seed()
        val seriesReads = MutableStateFlow(listOf(at(2023, 8)))
        val tracker = tracker(MAIN.profileId)
        val seen = mutableListOf<WrappedStatsEntryState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source(tracker, ReadTimestampsSeriesRepository(seriesReads))
                .observeEntryState(flowOf(MAIN), flowOf(MAIN.profileId), ZoneOffset.UTC) { LocalDate.of(2026, 6, 10) }
                .collect { seen += it }
        }
        runCurrent()
        assertEquals(listOf(2026, 2025, 2023), seen.last().availableYears)

        seriesReads.value = emptyList()
        runCurrent()

        assertEquals(listOf(2026, 2025), seen.last().availableYears)
        tracker.close()
    }

    private suspend fun seed() {
        codices.ensureCodex(mainCodex, "Art")
        codices.ensureCodex(altCodex, "Alt")
        codices.restoreItems(
            listOf(
                CodexItem(mainCodex, thisYear.id, at(2026, 3)),
                CodexItem(mainCodex, lastYear.id, at(2025, 3)),
                CodexItem(altCodex, altPost.id, at(2026, 4)),
            ),
            listOf(thisYear, lastYear, altPost),
        )
        statistics.addUsage(MAIN.profileId, listOf(usage(2026, 60_000L)))
        statistics.addUsage(MAIN.profileId, listOf(usage(2025, 7_000L)))
        statistics.addUsage(ALT.profileId, listOf(usage(2026, 1_000L)))
    }

    private suspend fun TestScope.tracker(profileId: String): AppUsageTracker {
        var time = 0L
        val tracker = AppUsageTracker(statistics, backgroundScope, { time }, tickIntervalMs = 0L, clock = clock, initialProfileId = profileId)
        tracker.onForeground()
        tracker.awaitIdle()
        time += 5_000L
        tracker.refreshLiveUsage()
        tracker.awaitIdle()
        return tracker
    }

    private fun TestScope.source(tracker: AppUsageTracker, series: SeriesRepository? = null) =
        WrappedRecapSource(statistics, codices, likes, tracker, seriesRepository = series, computationDispatcher = UnconfinedTestDispatcher(testScheduler))

    private fun com.theoriacodex.app.statistics.WrappedRecap.time() = slides.filterIsInstance<WrappedSlide.Time>().singleOrNull()

    private fun usage(year: Int, totalMs: Long) = DailyUsageDuration(LocalDate.of(year, 5, 1), DailyActivity(totalForegroundMs = totalMs))

    private fun at(year: Int, month: Int) = LocalDate.of(year, month, 2).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private companion object {
        val MAIN = RecommendationProfile("profile-main", "Main")
        val ALT = RecommendationProfile("profile-alt", "Alt")
    }
}

private class ReadTimestampsSeriesRepository(private val timestamps: Flow<List<Long>>) : SeriesRepository {
    override fun observeFollowed() = flowOf(emptyList<com.theoriacodex.data.repository.FollowedSeries>())
    override fun observeSeries(id: SeriesId): Flow<StoredSeries?> = flowOf(null)
    override fun observeEntries(id: SeriesId): Flow<List<StoredSeriesEntry>> = flowOf(emptyList())
    override fun observeReadActivityTimestamps(): Flow<List<Long>> = timestamps
    override suspend fun series(id: SeriesId): StoredSeries? = null
    override suspend fun entries(id: SeriesId): List<StoredSeriesEntry> = emptyList()
    override suspend fun store(series: Series, entries: List<SeriesEntry>?) = emptyList<SeriesEntry>()
    override suspend fun storeEntries(id: SeriesId, entries: List<SeriesEntry>, seriesMemo: String?) = emptyList<SeriesEntry>()
    override suspend fun setFollowed(id: SeriesId, followed: Boolean) = Unit
    override suspend fun setReadingMode(id: SeriesId, mode: GalleryReadingMode) = Unit
    override suspend fun setPageLayout(id: SeriesId, layout: PageLayout) = Unit
    override suspend fun setDownloadNewChapters(id: SeriesId, on: Boolean) = Unit
    override suspend fun setPreferredGroup(id: SeriesId, group: String?) = Unit
    override suspend fun setChaptersShareFirstPage(id: SeriesId) = Unit
    override suspend fun setAllRead(id: SeriesId, read: Boolean) = com.theoriacodex.data.repository.EntryProgressRestore()
    override suspend fun setEntriesRead(id: SeriesId, entryAddresses: List<String>, read: Boolean) =
        com.theoriacodex.data.repository.EntryProgressRestore()
    override suspend fun restoreProgress(id: SeriesId, restore: com.theoriacodex.data.repository.EntryProgressRestore) = Unit
    override suspend fun recordProgress(id: SeriesId, entryAddress: String, position: Long, length: Long?, pageOffset: Float?) = Unit
    override suspend fun moveSeries(from: SeriesId, to: Series, entries: List<SeriesEntry>) = false
}
