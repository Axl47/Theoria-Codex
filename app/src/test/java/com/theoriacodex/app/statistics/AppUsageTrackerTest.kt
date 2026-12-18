package com.theoriacodex.app.statistics

import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.ui.statisticsUsageCategory
import com.theoriacodex.data.repository.CodexUsageTarget
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.DailyUsageDuration
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.data.repository.StatisticsRepository
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUsageTrackerTest {
    @Test
    fun `going to the background saves its usage and then flushes pending writes (ADR 0215)`() = runTest {
        var elapsed = 0L
        val calls = mutableListOf<String>()
        val memory = InMemoryStatisticsRepository()
        val repository = object : StatisticsRepository by memory {
            override suspend fun addUsage(profileId: String, dailyUsage: List<DailyUsageDuration>, codexTarget: CodexUsageTarget?) {
                memory.addUsage(profileId, dailyUsage, codexTarget)
                calls += "usage"
            }
        }
        val tracker = AppUsageTracker(repository, this, { elapsed }, tickIntervalMs = 0L, flushPendingWrites = { calls += "flush" })
        tracker.onForeground()
        tracker.awaitIdle()
        elapsed = 2_000L

        tracker.onBackground()
        tracker.awaitIdle()

        assertEquals(listOf("usage", "flush"), calls)
        tracker.close()
    }

    @Test
    fun `events count from when they happen, not from when a slow store lets them be handled (ADR 0186)`() = runTest {
        var elapsed = 0L
        val stored = CompletableDeferred<Unit>()
        val memory = InMemoryStatisticsRepository()
        val repository = object : StatisticsRepository by memory {
            override suspend fun recordAppOpen(profileId: String) {
                stored.await()
                memory.recordAppOpen(profileId)
            }
            override suspend fun addUsage(profileId: String, dailyUsage: List<DailyUsageDuration>, codexTarget: CodexUsageTarget?) {
                stored.await()
                memory.addUsage(profileId, dailyUsage, codexTarget)
            }
        }
        val tracker = AppUsageTracker(repository, this, { elapsed }, tickIntervalMs = 0L)
        tracker.onForeground()
        runCurrent()
        elapsed = 50L
        tracker.onCategoryChanged(StatisticsUsageCategory.BROWSING)
        elapsed = 300L
        tracker.onBackground()
        elapsed = 1_100L
        stored.complete(Unit)
        tracker.awaitIdle()

        val lifetime = memory.observeLifetime(MAIN).first()
        assertEquals(300L, lifetime.totalForegroundMs)
        assertEquals(250L, lifetime.browsingMs)
        tracker.close()
    }

    @Test
    fun `live midnight slices are memory only and flush exactly once including Other`() = runTest {
        var elapsed = 0L
        val zone = java.time.ZoneId.of("America/Puerto_Rico")
        val date = java.time.LocalDate.now(zone)
        val clock = java.time.Clock.fixed(date.atTime(23, 59, 59).atZone(zone).toInstant(), zone)
        val repository = InMemoryStatisticsRepository()
        val tracker = AppUsageTracker(repository, this, { elapsed }, tickIntervalMs = 0L, clock = clock)
        tracker.onForeground()
        tracker.awaitIdle()
        elapsed = 3_000L
        tracker.refreshLiveUsage()
        tracker.awaitIdle()
        val settled = repository.observeLifetime(MAIN).first()
        assertEquals(0L, settled.totalForegroundMs)
        assertEquals(0L, settled.history.values.sumOf { it.totalForegroundMs })
        val live = StatisticsProjection.build(settled).withLiveUsage(tracker.liveUsage.value)
        assertEquals(listOf(1_000L, 2_000L), live.history.map { it.totalForegroundMs })
        assertEquals(0L, live.history.sumOf { it.browsingMs + it.watchingMs + it.codexMs })
        tracker.onBackground()
        tracker.awaitIdle()
        val flushed = repository.observeLifetime(MAIN).first()
        assertEquals(live.history, StatisticsProjection.build(flushed).history)
        assertEquals(3_000L, flushed.totalForegroundMs)
        assertEquals(0L, tracker.liveUsage.value.delta.totalMs)
        tracker.close()
    }

    @Test
    fun `codex timing follows collection and selected media and excludes background and unrelated routes`() = runTest {
        var time = 0L
        val repository = InMemoryStatisticsRepository()
        val tracker = AppUsageTracker(repository, this, { time }, tickIntervalMs = 0L)
        suspend fun target(value: com.theoriacodex.data.repository.CodexUsageTarget?) {
            tracker.onCodexTargetChanged(value)
            tracker.awaitIdle()
        }
        tracker.onForeground()
        target(CodexUsageTarget("first"))
        time = 100L
        target(CodexUsageTarget("first", "PIXIV:1", video = true))
        time = 350L
        target(CodexUsageTarget("first", "PIXIV:1"))
        time = 400L
        tracker.onBackground()
        tracker.awaitIdle()
        time = 10_000L
        tracker.onForeground()
        tracker.awaitIdle()
        time = 10_050L
        target(CodexUsageTarget("second"))
        time = 10_100L
        target(null)
        time = 20_000L
        tracker.onBackground()
        tracker.awaitIdle()
        val stats = repository.observeLifetime(MAIN).first().codexStatistics
        assertEquals(100L, stats.getValue("first").browsingMs)
        assertEquals(350L, stats.getValue("first").watchingMs)
        assertEquals(250L, stats.getValue("first").posts.getValue("PIXIV:1").videoMs)
        assertEquals(100L, stats.getValue("first").posts.getValue("PIXIV:1").imageMs)
        assertEquals(50L, stats.getValue("second").browsingMs)
        tracker.close()
    }

    @Test
    fun `foreground timing uses mutually exclusive categories and ignores duplicate lifecycle events (ADR 0030)`() = runTest {
        var elapsedMs = 0L
        val repository = InMemoryStatisticsRepository()
        val tracker = AppUsageTracker(
            repository = repository,
            scope = this,
            elapsedRealtime = { elapsedMs },
            tickIntervalMs = 0L,
        )

        tracker.onCategoryChanged(StatisticsUsageCategory.BROWSING)
        tracker.onForeground()
        tracker.onForeground()
        tracker.awaitIdle()
        elapsedMs = 2_500L
        tracker.refreshLiveUsage()
        tracker.awaitIdle()
        assertEquals(2_500L, tracker.liveUsage.value.delta.totalMs)
        assertEquals(2_500L, tracker.liveUsage.value.delta.browsingMs)

        tracker.onCategoryChanged(StatisticsUsageCategory.WATCHING)
        tracker.awaitIdle()
        elapsedMs = 4_000L
        tracker.onCategoryChanged(StatisticsUsageCategory.READING)
        tracker.awaitIdle()
        elapsedMs = 4_700L
        tracker.onCategoryChanged(StatisticsUsageCategory.ANIME)
        tracker.awaitIdle()
        elapsedMs = 5_000L
        tracker.onBackground()
        tracker.onBackground()
        tracker.awaitIdle()

        val statistics = repository.observeLifetime(MAIN).first()
        assertEquals(1L, statistics.appOpenCount)
        assertEquals(5_000L, statistics.totalForegroundMs)
        assertEquals(2_500L, statistics.browsingMs)
        assertEquals(1_500L, statistics.watchingMs)
        assertEquals(0L, statistics.codexMs)
        assertEquals(700L, statistics.readingMs)
        assertEquals(300L, statistics.animeMs)
        val day = statistics.history.values.single()
        assertEquals(listOf(5_000L, 2_500L, 1_500L, 0L, 700L, 300L),
            listOf(day.totalForegroundMs, day.browsingMs, day.watchingMs, day.codexMs, day.readingMs, day.animeMs))
        assertEquals(0L, tracker.liveUsage.value.delta.totalMs)
        tracker.close()
    }

    @Test
    fun `returning from background records one new open and uncategorized time remains total only (ADR 0030)`() = runTest {
        var elapsedMs = 10L
        val repository = InMemoryStatisticsRepository()
        val tracker = AppUsageTracker(repository, this, { elapsedMs }, tickIntervalMs = 0L)

        tracker.onForeground()
        tracker.awaitIdle()
        elapsedMs = 1_010L
        tracker.onBackground()
        tracker.awaitIdle()
        elapsedMs = 2_010L
        tracker.onForeground()
        tracker.awaitIdle()
        elapsedMs = 2_510L
        tracker.onBackground()
        tracker.awaitIdle()

        val statistics = repository.observeLifetime(MAIN).first()
        assertEquals(2L, statistics.appOpenCount)
        assertEquals(1_500L, statistics.totalForegroundMs)
        assertEquals(0L, statistics.browsingMs)
        assertEquals(0L, statistics.watchingMs)
        assertEquals(0L, statistics.codexMs)
        tracker.close()
    }

    @Test
    fun `a session across New Year splits general and Codex media time into each year (ADR 0030)`() = runTest {
        var elapsed = 0L
        val clock = Clock.fixed(LocalDateTime.of(2026, 12, 31, 23, 55).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val repository = InMemoryStatisticsRepository(clock = clock)
        val tracker = AppUsageTracker(repository, this, { elapsed }, tickIntervalMs = 0L, clock = clock)
        tracker.onCategoryChanged(StatisticsUsageCategory.WATCHING)
        tracker.onForeground()
        tracker.onCodexTargetChanged(CodexUsageTarget("codex", "PIXIV:1", video = true))
        tracker.awaitIdle()
        elapsed = 900_000L
        tracker.onBackground()
        tracker.awaitIdle()

        for ((year, expected) in listOf(2026 to 300_000L, 2027 to 600_000L)) {
            val statistics = requireNotNull(repository.observeYear(MAIN, year).first()).statistics
            assertEquals(expected, statistics.totalForegroundMs)
            assertEquals(expected, statistics.watchingMs)
            assertEquals(expected, statistics.history.values.single().totalForegroundMs)
            assertEquals(expected, statistics.codexStatistics.getValue("codex").posts.getValue("PIXIV:1").videoMs)
        }
        assertEquals(900_000L, repository.observeLifetime(MAIN).first().totalForegroundMs)
        tracker.close()
    }

    @Test
    fun `switching profiles mid-session closes the old interval and credits later time to the new profile (ADR 0215)`() = runTest {
        var elapsed = 0L
        val repository = InMemoryStatisticsRepository()
        val tracker = AppUsageTracker(repository, this, { elapsed }, tickIntervalMs = 0L)
        tracker.onForeground()
        tracker.onCodexTargetChanged(CodexUsageTarget("codex"))
        tracker.awaitIdle()
        elapsed = 1_000L
        tracker.onProfileChanged(ALT)
        tracker.awaitIdle()

        assertEquals(1_000L, repository.observeLifetime(MAIN).first().totalForegroundMs)
        assertEquals(1_000L, repository.observeLifetime(MAIN).first().codexStatistics.getValue("codex").browsingMs)
        assertEquals(ALT, tracker.liveUsage.value.profileId)
        assertEquals(0L, tracker.liveUsage.value.delta.totalMs)

        elapsed = 3_000L
        tracker.onBackground()
        tracker.awaitIdle()

        val main = repository.observeLifetime(MAIN).first()
        val alt = repository.observeLifetime(ALT).first()
        assertEquals(listOf(1L, 1_000L), listOf(main.appOpenCount, main.totalForegroundMs))
        assertEquals(listOf(0L, 2_000L), listOf(alt.appOpenCount, alt.totalForegroundMs))
        assertEquals(emptyMap<String, Any>(), alt.codexStatistics)
        tracker.close()
    }

    @Test
    fun `a foreground minute is checkpointed to the store without going to the background (ADR 0215)`() = runTest {
        var elapsed = 0L
        val repository = InMemoryStatisticsRepository()
        val tracker = AppUsageTracker(repository, this, { elapsed }, tickIntervalMs = 0L)
        tracker.onCategoryChanged(StatisticsUsageCategory.WATCHING)
        tracker.onForeground()
        tracker.awaitIdle()
        elapsed = 60_000L
        tracker.refreshLiveUsage()
        tracker.awaitIdle()

        assertEquals(60_000L, repository.observeLifetime(MAIN).first().totalForegroundMs)
        assertEquals(0L, tracker.liveUsage.value.delta.totalMs)

        elapsed = 61_000L
        tracker.refreshLiveUsage()
        tracker.awaitIdle()

        assertEquals(60_000L, repository.observeLifetime(MAIN).first().totalForegroundMs)
        assertEquals(1_000L, tracker.liveUsage.value.delta.totalMs)
        tracker.close()
    }

    @Test
    fun `route categories map home tabs and secondary destinations without overlap (ADR 0030)`() {
        val codices = LibrarySection.Codices
        assertEquals(StatisticsUsageCategory.BROWSING, statisticsUsageCategory("home", "search", codices))
        assertEquals(StatisticsUsageCategory.BROWSING, statisticsUsageCategory("home", "for_you", codices))
        assertEquals(StatisticsUsageCategory.BROWSING, statisticsUsageCategory("home", "library", LibrarySection.History))
        assertEquals(StatisticsUsageCategory.CODEX, statisticsUsageCategory("home", "library", codices))
        assertNull(statisticsUsageCategory("settings-screen", "search", codices))
        assertEquals(StatisticsUsageCategory.WATCHING, statisticsUsageCategory("viewer", "search", codices))
        val reading = session(ViewerStreamSource.SERIES, ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT))
        assertEquals(StatisticsUsageCategory.READING, statisticsUsageCategory("viewer", "series", codices, reading))
        val watching = session(ViewerStreamSource.SERIES, ViewerSeries.Watching())
        assertEquals(StatisticsUsageCategory.ANIME, statisticsUsageCategory("viewer", "series", codices, watching))
        assertEquals(StatisticsUsageCategory.BROWSING, statisticsUsageCategory("creator-profile", "library", codices))
        assertEquals(StatisticsUsageCategory.CODEX, statisticsUsageCategory("codex/detail/{codexId}", "search", codices))
        assertEquals(StatisticsUsageCategory.CODEX, statisticsUsageCategory("library-search/{profileId}", "search", codices))
    }

    private fun session(stream: ViewerStreamSource, series: ViewerSeries? = null) =
        ViewerSession(emptyList(), ViewerLaunchContext("query", 0, stream, scrollOffsetHint = 0), series = series)

    private companion object {
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
        const val ALT = "alt"
    }
}
