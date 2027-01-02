package com.theoriacodex.app.settings

import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.statistics.AppUsageTracker
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsStatisticsSourceTest {
    @Test
    fun `current library projection follows the active profile and keeps each profile's counters apart`() = runTest {
        val codexRepository = InMemoryCodexRepository()
        val statisticsRepository = InMemoryStatisticsRepository()
        val mainCodex = codexRepository.ensureCodex(
            profileScopedCodexId("profile-main", "main"),
            "Main collection",
        )
        val altCodex = codexRepository.ensureCodex(
            profileScopedCodexId("profile-alt", "alt"),
            "Alt collection",
        )
        codexRepository.addItem(mainCodex.codexId, post(SourceKey.PIXIV, "main"))
        codexRepository.addItem(altCodex.codexId, post(SourceKey.GELBOORU, "alt"))
        statisticsRepository.recordWatchedPost(MAIN, SourceKey.HITOMI, setOf("watched"))
        statisticsRepository.recordCodexEntry(MAIN, mainCodex.codexId)
        val tracker = AppUsageTracker(
            repository = statisticsRepository,
            scope = backgroundScope,
            elapsedRealtime = { 0L },
            tickIntervalMs = 0L,
        )
        val profiles = MutableStateFlow("profile-main")
        val source = SettingsStatisticsSource(statisticsRepository, codexRepository, tracker)

        val main = source.observe(profiles).first { summary -> summary.savedPostCount == 1L }
        profiles.value = "profile-alt"
        val alt = source.observe(profiles).first { summary ->
            summary.savedSources.singleOrNull()?.source == SourceKey.GELBOORU
        }

        assertEquals(SourceKey.PIXIV, main.savedSources.single().source)
        assertEquals(1L, main.activity.watchedPostCount)
        assertEquals(SourceKey.GELBOORU, alt.savedSources.single().source)
        assertEquals(0L, alt.activity.watchedPostCount)
        assertEquals(1L, main.codices.single { it.codexId == mainCodex.codexId }.entries)
        assertEquals(0L, alt.codices.single { it.codexId == altCodex.codexId }.entries)
        assertEquals(null, alt.codices.find { it.codexId == mainCodex.codexId })
        tracker.close()
    }

    @Test
    fun `live timer and lifetime updates reuse the saved content projection`() = runTest {
        val codices = InMemoryCodexRepository()
        val statistics = InMemoryStatisticsRepository()
        val codex = codices.ensureCodex(profileScopedCodexId("profile-main", "counted"), "Counted")
        var tagReads = 0
        val tags = object : AbstractList<String>() {
            override val size = 20
            override fun get(index: Int): String { tagReads++; return "tag$index" }
        }
        codices.addItem(codex.codexId, post(SourceKey.PIXIV, "counted").copy(canonicalTags = tags, taxonomy = emptyList()))
        var time = 0L
        val tracker = AppUsageTracker(statistics, backgroundScope, elapsedRealtime = { time }, tickIntervalMs = 0L)
        val source = SettingsStatisticsSource(statistics, codices, tracker, StandardTestDispatcher(testScheduler))
        val observed = mutableListOf<com.theoriacodex.app.statistics.StatisticsSummary>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.observe(MutableStateFlow("profile-main")).collect { observed += it }
        }
        tracker.onForeground()
        runCurrent()
        val readsAfterContent = tagReads
        repeat(3) {
            time += 1_000L
            tracker.refreshLiveUsage()
            statistics.recordSearch(MAIN, setOf(SourceKey.PIXIV))
            runCurrent()
        }
        assertEquals(readsAfterContent, tagReads)
        assertEquals(3_000L, observed.last().activity.totalForegroundMs)
        assertEquals(3L, observed.last().activity.searchCount)
        assertEquals(1L, observed.last().savedPostCount)
        codices.addItem(codex.codexId, post(SourceKey.GELBOORU, "new"))
        runCurrent()
        assertEquals(2L, observed.last().savedPostCount)
        org.junit.Assert.assertTrue(tagReads > readsAfterContent)
        tracker.close()
    }

    @Test
    fun `profile rows hold their own totals and saved posts and live usage reaches only the tracked profile (ADR 0086)`() = runTest {
        val memory = InMemoryCodexRepository()
        var postQueries = 0
        val codices = object : CodexRepository by memory {
            override fun observeLibraryPosts(codexIds: Set<String>) = memory.observeLibraryPosts(codexIds).onStart { postQueries++ }
            override fun observeSavedPostIds(codexIds: Set<String>) = memory.observeSavedPostIds(codexIds).onStart { postQueries++ }
        }
        val statistics = InMemoryStatisticsRepository()
        val mainCodex = memory.ensureCodex(profileScopedCodexId(MAIN, "main"), "Main collection")
        val altCodex = memory.ensureCodex(profileScopedCodexId(ALT, "alt"), "Alt collection")
        memory.addItem(mainCodex.codexId, post(SourceKey.PIXIV, "a"))
        memory.addItem(altCodex.codexId, post(SourceKey.GELBOORU, "b"))
        memory.addItem(altCodex.codexId, post(SourceKey.GELBOORU, "c"))
        statistics.recordWatchedPost(MAIN, SourceKey.PIXIV, setOf("watched"))
        repeat(2) { statistics.recordSearch(ALT, setOf(SourceKey.GELBOORU)) }
        var time = 0L
        val tracker = AppUsageTracker(statistics, backgroundScope, { time }, tickIntervalMs = 0L, initialProfileId = ALT)
        val source = SettingsStatisticsSource(statistics, codices, tracker, StandardTestDispatcher(testScheduler))
        val profiles = flowOf(listOf(RecommendationProfile(MAIN, "Main"), RecommendationProfile(ALT, "Alt")))
        val observed = mutableListOf<com.theoriacodex.app.statistics.StatisticsSummary>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.observe(MutableStateFlow(MAIN), profiles).collect { observed += it }
        }
        tracker.onForeground()
        runCurrent()
        val settled = observed.last()
        val queriesBeforeLiveUsage = postQueries
        val rows = settled.profiles.associate { it.profileId to it.overall }

        assertEquals(listOf(1L, 0L, 1L), listOf(settled.activity.watchedPostCount, settled.activity.searchCount, settled.savedPostCount))
        assertEquals(listOf(1L, 0L), listOf(rows.getValue(MAIN).activity.watchedPostCount, rows.getValue(MAIN).activity.searchCount))
        assertEquals(listOf(0L, 2L), listOf(rows.getValue(ALT).activity.watchedPostCount, rows.getValue(ALT).activity.searchCount))
        assertEquals(setOf(PostId(SourceKey.PIXIV, "a")), rows.getValue(MAIN).savedPostIds)
        assertEquals(setOf(PostId(SourceKey.GELBOORU, "b"), PostId(SourceKey.GELBOORU, "c")), rows.getValue(ALT).savedPostIds)

        time = 2_000L
        tracker.refreshLiveUsage()
        runCurrent()
        val live = observed.last()
        val liveRows = live.profiles.associate { it.profileId to it.overall }

        assertEquals(0L, live.activity.totalForegroundMs)
        assertEquals(0L, liveRows.getValue(MAIN).activity.totalForegroundMs)
        assertEquals(2_000L, liveRows.getValue(ALT).activity.totalForegroundMs)
        assertEquals(queriesBeforeLiveUsage, postQueries)
        tracker.close()
    }

    private fun post(source: SourceKey, id: String): Post {
        return Post(
            id = PostId(source, id),
            preview = ImageRef(url = null, localPath = null, mime = null),
            full = null,
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = listOf("saved"),
            rawTags = listOf("saved"),
            authorName = null,
            createdAtEpochMs = null,
        )
    }

    private companion object {
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
        const val ALT = "profile-alt"
    }
}
