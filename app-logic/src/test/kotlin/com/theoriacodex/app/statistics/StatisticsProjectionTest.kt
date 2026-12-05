package com.theoriacodex.app.statistics

import com.theoriacodex.data.repository.DailyActivity
import com.theoriacodex.data.repository.DailyUsageDuration
import com.theoriacodex.data.repository.CodexStatistics
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.ScopedUsageDurationDelta
import com.theoriacodex.data.repository.SearchedTagKey
import com.theoriacodex.data.repository.StatisticsCoverage
import com.theoriacodex.data.repository.StatisticsTagKey
import com.theoriacodex.data.repository.YearlyStatistics
import com.theoriacodex.data.repository.UsageDurationDelta
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatisticsProjectionTest {
    @Test
    fun `individual codices rank by watching and top five retain full breakdown denominators`() {
        val posts = (1..6).associate { index ->
            "PIXIV:$index" to com.theoriacodex.data.repository.CodexPostStatistics(
                label = "Post $index", opens = index.toLong(), videoMs = index * 100L,
            )
        }
        val rows = codexStatistics(LifetimeStatistics(
            codexEntryCounts = mapOf("first" to 4L),
            codexStatistics = mapOf(
                "first" to com.theoriacodex.data.repository.CodexStatistics(100L, 2100L, posts),
                "second" to com.theoriacodex.data.repository.CodexStatistics(0L, 3000L),
                "hidden" to com.theoriacodex.data.repository.CodexStatistics(0L, 9000L),
            ),
        ), listOf(codex("first", "First"), codex("second", "Second")))
        assertEquals(listOf("second", "first"), rows.map { it.codexId })
        val first = rows.last()
        assertEquals(4L, first.entries)
        assertEquals(21L, first.postsSeen)
        assertEquals(5, first.topOpened.size)
        assertEquals("Post 6", first.topOpened.first().label)
        assertEquals(29, first.topOpened.first().percentage)
        assertEquals(600L, first.topVideos.first().value)
        assertEquals(emptyList<CodexPostStatistic>(), first.topImages)
    }

    @Test
    fun `a Codex summary keeps every recorded post beyond its top five (ADR 0086)`() {
        val posts = (1..7).associate { index ->
            "PIXIV:$index" to com.theoriacodex.data.repository.CodexPostStatistics(label = "Post $index", opens = index.toLong())
        } + ("PIXIV:8" to com.theoriacodex.data.repository.CodexPostStatistics(label = "Post 8", videoMs = 9L))
        val rows = codexStatistics(
            LifetimeStatistics(codexStatistics = mapOf("first" to com.theoriacodex.data.repository.CodexStatistics(0L, 0L, posts))),
            listOf(codex("first", "First")),
        )

        assertEquals(5, rows.single().topOpened.size)
        assertEquals(posts, rows.single().posts)
    }

    @Test
    fun `only a launch from a Codex carries a Codex id (ADR 0086)`() {
        fun launch(hash: String, source: ViewerStreamSource) = ViewerLaunchContext(hash, 0, source, 0)

        assertEquals("abc", statisticsCodexId(launch("codex:abc", ViewerStreamSource.CODEX)))
        val others = ViewerStreamSource.entries.filterNot { it == ViewerStreamSource.CODEX }
        others.forEach { source -> assertNull(source.name, statisticsCodexId(launch("codex:abc", source))) }
        assertNull(statisticsCodexId(launch("codex:", ViewerStreamSource.CODEX)))
        assertNull(statisticsCodexId(launch("recents:abc", ViewerStreamSource.CODEX)))
        assertNull(statisticsCodexId(launch("library:main", ViewerStreamSource.CODEX)))
        assertNull(statisticsCodexId(null))
    }

    @Test
    fun `projection combines live usage and deduplicates saved posts across Codices`() {
        val shared = post(SourceKey.PIXIV, "1", listOf("Blue Hair", "portrait"))
        val other = post(SourceKey.GELBOORU, "2", listOf("blue_hair"))
        val first = codex("first", "First")
        val second = codex("second", "Second")

        val summary = StatisticsProjection.build(
            lifetime = LifetimeStatistics(
                totalForegroundMs = 1_000L,
                browsingMs = 500L,
                codexEntryCounts = mapOf("first" to 3L),
            ),
            liveUsage = UsageDurationDelta(totalMs = 2_000L, watchingMs = 2_000L),
            codices = listOf(first, second),
            postsByCodex = mapOf(
                first.codexId to listOf(shared, other),
                second.codexId to listOf(shared),
            ),
        )

        assertEquals(3_000L, summary.totalForegroundMs)
        assertEquals(500L, summary.browsingMs)
        assertEquals(2_000L, summary.watchingMs)
        assertEquals(2L, summary.savedPostCount)
        assertEquals(listOf(1L, 1L), summary.savedSources.map { row -> row.count })
        assertEquals("First", summary.mostUsedCodex?.name)
        assertEquals(3L, summary.mostUsedCodex?.entryCount)
        assertEquals("Second", summary.leastUsedCodex?.name)
        assertEquals(0L, summary.leastUsedCodex?.entryCount)
    }

    @Test
    fun `series time reaches the projection overall and per day, stored and live`() {
        val today = LocalDate.now()
        val lifetime = LifetimeStatistics(
            history = mapOf(today to DailyActivity(totalForegroundMs = 300L, readingMs = 100L, animeMs = 200L)),
            totalForegroundMs = 300L,
            readingMs = 100L,
            animeMs = 200L,
        )
        val live = UsageDurationDelta(totalMs = 50L, animeMs = 50L)
            .let { it.copy(dailyUsage = listOf(DailyUsageDuration(today, it))) }

        val built = StatisticsProjection.build(lifetime, live)
        val overlaid = StatisticsProjection.build(lifetime).withLiveUsage(live)

        listOf(built, overlaid).forEach { summary ->
            assertEquals(listOf(100L, 250L), listOf(summary.readingMs, summary.animeMs))
            assertEquals(listOf(100L, 250L), summary.history.single().let { listOf(it.readingMs, it.animeMs) })
        }
    }

    @Test
    fun `source and tag percentages use post or search denominators without forcing a partition`() {
        val summary = StatisticsProjection.build(
            lifetime = LifetimeStatistics(
                watchedPostCount = 4L,
                watchedBySource = mapOf(SourceKey.PIXIV to 3L, SourceKey.GELBOORU to 1L),
                watchedByTag = mapOf(
                    StatisticsTagKey(SourceKey.PIXIV, "blue hair") to 3L,
                    StatisticsTagKey(SourceKey.PIXIV, "portrait") to 2L,
                ),
                searchCount = 2L,
                searchesBySource = mapOf(SourceKey.PIXIV to 2L, SourceKey.GELBOORU to 2L),
            )
        )

        assertEquals(listOf(75, 25), summary.watchedSources.map { row -> row.percentage })
        assertEquals(listOf(75, 50), summary.topWatchedTags.map { row -> row.percentage })
        assertEquals(listOf(100, 100), summary.searchSources.map { row -> row.percentage })
    }

    @Test
    fun `tag ranking is source aware deterministic and limited to five`() {
        val counts = (0 until 6).associate { index ->
            StatisticsTagKey(
                source = if (index == 0) SourceKey.GELBOORU else SourceKey.PIXIV,
                tag = "tag-$index",
            ) to (6L - index)
        }

        val rows = StatisticsProjection.build(
            lifetime = LifetimeStatistics(watchedPostCount = 10L, watchedByTag = counts)
        ).topWatchedTags

        assertEquals(5, rows.size)
        assertEquals(StatisticsTagKey(SourceKey.GELBOORU, "tag-0"), rows.first().key)
        assertEquals(listOf(6L, 5L, 4L, 3L, 2L), rows.map { row -> row.count })
    }

    @Test
    fun `empty Codex collection has explicit null rankings`() {
        val summary = StatisticsProjection.build(LifetimeStatistics())

        assertEquals(0L, summary.savedPostCount)
        assertNull(summary.mostUsedCodex)
        assertNull(summary.leastUsedCodex)
        assertEquals(emptyList<SourceStatistic>(), summary.topCodexSources)
    }

    @Test
    fun `a past year keeps every recorded day and only that year's live usage (ADR 0086)`() {
        val days = (0L until 364L).associate { LocalDate.of(2026, 1, 1).plusDays(it) to DailyActivity(totalForegroundMs = 10L) }
        val live = UsageDurationDelta(totalMs = 70L, readingMs = 70L, dailyUsage = listOf(
            DailyUsageDuration(LocalDate.of(2026, 12, 31), UsageDurationDelta(totalMs = 30L, readingMs = 30L)),
            DailyUsageDuration(LocalDate.of(2027, 1, 1), UsageDurationDelta(totalMs = 40L, readingMs = 40L)),
        ))
        val yearly = YearlyStatistics(
            "profile-alt", 2026,
            LifetimeStatistics(history = days, totalForegroundMs = 3_640L),
            StatisticsCoverage(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 30), recordedDays = 364),
        )

        val summary = StatisticsProjection.buildYear(yearly, liveUsage = ScopedUsageDurationDelta("profile-alt", live))
        val mismatched = StatisticsProjection.buildYear(yearly, liveUsage = ScopedUsageDurationDelta("profile-main", live))

        assertEquals(365, summary.history.size)
        assertEquals(LocalDate.of(2026, 12, 31), summary.coverage.lastDatedActivity)
        assertEquals(365, summary.coverage.recordedDays)
        assertEquals(30L, summary.history.last().totalForegroundMs)
        assertEquals(listOf(3_670L, 30L), listOf(summary.totalForegroundMs, summary.readingMs))
        assertEquals("profile-alt", summary.profileId)
        assertEquals(364, mismatched.history.size)
        assertEquals(3_640L, mismatched.totalForegroundMs)
    }

    @Test
    fun `a year names its Codices live, then saved, then system, then deleted`() {
        val yearly = YearlyStatistics("profile-main", 2026, LifetimeStatistics(
            codexStatistics = mapOf(
                "live" to CodexStatistics(watchingMs = 4L, name = "Old"),
                "snapshot" to CodexStatistics(watchingMs = 3L, name = "Trip"),
                "system:saved" to CodexStatistics(watchingMs = 2L),
            ),
            codexEntryCounts = mapOf("gone" to 1L),
        ))

        val rows = StatisticsProjection.buildYear(yearly, codices = listOf(codex("live", "Renamed"))).codices

        assertEquals(listOf("Renamed", "Trip", "Saved", "Deleted Codex"), rows.map { it.name })
        assertEquals(1L, rows.last().entries)
    }

    @Test
    fun `a year ranks watched and searched tags and carries floors, thumbnails and coverage`() {
        val coverage = StatisticsCoverage(recordedDays = 3, hasUndatedLegacyActivity = true)
        val yearly = YearlyStatistics("profile-main", 2026, LifetimeStatistics(
            watchedPostCount = 4L,
            watchedByTag = (1..12).associate { StatisticsTagKey(SourceKey.PIXIV, "tag-$it") to it.toLong() },
            watchedTagFloors = mapOf(SourceKey.PIXIV to 1L),
            searchCount = 4L,
            searchesByTag = mapOf(
                SearchedTagKey(SourceKey.PIXIV, SearchTerm("wolf")) to 1L,
                SearchedTagKey(SourceKey.GELBOORU, SearchTerm("fox")) to 3L,
            ),
            thumbnails = mapOf("PIXIV:1" to "thumb"),
        ), coverage)

        val summary = StatisticsProjection.buildYear(yearly)

        assertEquals(10, summary.topWatchedTags.size)
        assertEquals("tag-12", summary.topWatchedTags.first().key.tag)
        assertEquals(listOf("fox" to 75, "wolf" to 25), summary.topSearchedTags.map { it.key.term.value to it.percentage })
        assertEquals(mapOf(SourceKey.PIXIV to 1L), summary.watchedTagFloors)
        assertEquals(mapOf("PIXIV:1" to "thumb"), summary.thumbnails)
        assertEquals(coverage, summary.coverage)
        assertEquals(1, StatisticsProjection.buildYear(yearly, topTagLimit = 1).topSearchedTags.size)
    }

    @Test
    fun `live usage reaches only the summary of its own profile (ADR 0086)`() {
        val live = UsageDurationDelta(totalMs = 50L)
        val summary = StatisticsProjection.build(LifetimeStatistics(), profileId = "profile-main")

        assertEquals(summary, summary.withLiveUsage(ScopedUsageDurationDelta("profile-alt", live)))
        assertEquals(50L, summary.withLiveUsage(ScopedUsageDurationDelta("profile-main", live)).totalForegroundMs)
    }

    @Test
    fun `duration format is stable and zero safe`() {
        assertEquals("0h 00m 00s", formatStatisticsDuration(-1L))
        assertEquals("27h 03m 09s", formatStatisticsDuration(97_389_000L))
    }

    private fun codex(id: String, name: String): Codex {
        return Codex(codexId = id, name = name, createdAtEpochMs = 1L)
    }

    private fun post(source: SourceKey, id: String, tags: List<String>): Post {
        return Post(
            id = PostId(source, id),
            preview = ImageRef(url = null, localPath = null, mime = null),
            full = null,
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = tags,
            rawTags = tags,
            authorName = null,
            createdAtEpochMs = null,
        )
    }
}
