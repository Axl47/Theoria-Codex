package com.theoriacodex.app.statistics

import com.theoriacodex.app.media.PostFormat
import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.data.repository.CodexStatistics
import com.theoriacodex.data.repository.DailyActivity
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesKind
import java.time.LocalDate
import java.time.Month
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedRecapProjectionTest {
    @Test
    fun `a year without activity is only the summary`() {
        val recap = WrappedInputs().build()

        assertEquals(listOf(WrappedSlide.Summary::class), recap.slides.map { it::class })
        val summary = recap.slide<WrappedSlide.Summary>()!!
        assertEquals(0, summary.savedPostCount)
        assertNull(summary.topSource)
    }

    @Test
    fun `slides follow the editorial order and end with the summary`() {
        val inputs = WrappedInputs(statistics = LifetimeStatistics(activity = DailyActivity(totalForegroundMs = 1_000L), watchedBySource = mapOf(SourceKey.GELBOORU to 3L)))
        val a = still("a", tags = listOf("forest"))
        val b = still("b", tags = listOf("forest")).byArtist("Ink")
        val c = still("c", tags = listOf("forest")).byArtist("Ink")
        inputs.save("c1", a to at(2, 1), b to at(3, 1), c to at(4, 1))
        inputs.statistics = inputs.statistics.copy(
            codexStatistics = mapOf("c1" to CodexStatistics(watchingMs = 10L, posts = mapOf(statisticsPostKey(a.id) to CodexPostStatistics(opens = 1L)))),
        )
        inputs.series = listOf(
            seriesActivity("custom_mihon_1", "/m/a", "Alpha", emptyList(), listOf(at(5, 1))),
            seriesActivity("custom_aniyomi_2", "/a/x", "Xeno", emptyList(), listOf(at(6, 1))),
        )

        val recap = inputs.build()

        assertEquals(
            listOf(
                WrappedSlide.Cover::class, WrappedSlide.Time::class, WrappedSlide.ArchivingRhythm::class,
                WrappedSlide.MediaMix::class, WrappedSlide.TopCodex::class, WrappedSlide.MostRevisited::class,
                WrappedSlide.Sources::class, WrappedSlide.Tags::class,
                WrappedSlide.SeriesHistory::class, WrappedSlide.SeriesHistory::class, WrappedSlide.Summary::class,
            ),
            recap.slides.map { it::class },
        )
        val cover = recap.slide<WrappedSlide.Cover>()!!
        assertEquals(LocalDate.of(YEAR, 2, 1), cover.firstActiveDate)
        assertEquals(LocalDate.of(YEAR, 6, 1), cover.lastActiveDate)
        assertEquals(3, cover.savedPostCount)
    }

    @Test
    fun `likes count as a subset of saved posts and only this profile's codices in the year count`() {
        val inputs = WrappedInputs(
            codices = listOf(codex("c1"), codex(LIKES_CODEX), codex("old", createdAt = at(6, 1, year = YEAR - 1))),
        )
        val saved = still("saved")
        val liked = still("liked")
        inputs.save("c1", saved to at(3, 1), liked to at(5, 1), still("lastYear") to at(5, 1, year = YEAR - 1))
        inputs.save(LIKES_CODEX, liked to at(4, 1))
        inputs.save("foreign", still("foreign") to at(4, 2))
        inputs.likes = listOf(like(liked, at(4, 1)))

        val archiving = inputs.build().slide<WrappedSlide.ArchivingRhythm>()!!

        assertEquals(2, archiving.savedPostCount)
        assertEquals(1, archiving.likedPostCount)
        assertEquals(1, archiving.codicesCreated)
        val bookends = requireNotNull(archiving.bookends)
        assertEquals(statisticsPostKey(saved.id), bookends.first.key)
        assertEquals(statisticsPostKey(liked.id), bookends.latest.key)
        assertEquals(LocalDate.of(YEAR, 5, 1), bookends.latestSavedOn)
    }

    @Test
    fun `a bulk import never claims the first save or the rhythm, and an all-import year has no bookends`() {
        val inputs = WrappedInputs()
        val imported = (0 until 25).map { still("bulk$it") to at(1, 3, seconds = it.toLong()) }
        inputs.save("c1", *imported.toTypedArray())

        val bulkOnly = inputs.build().slide<WrappedSlide.ArchivingRhythm>()!!
        assertNull(bulkOnly.bookends)
        assertNull(bulkOnly.busiestMonth)
        assertNull(bulkOnly.busiestDay)

        val march = still("march")
        val june = still("june")
        inputs.save("c1", march to at(3, 1), june to at(6, 1))
        val rhythm = inputs.build().slide<WrappedSlide.ArchivingRhythm>()!!
        val bookends = requireNotNull(rhythm.bookends)

        assertEquals(statisticsPostKey(march.id), bookends.first.key)
        assertEquals(LocalDate.of(YEAR, 3, 1), bookends.firstSavedOn)
        assertEquals(statisticsPostKey(june.id), bookends.latest.key)
        assertEquals(listOf(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0), rhythm.monthlySaves)
        assertEquals(WrappedDayCount(LocalDate.of(YEAR, 3, 1), 1), rhythm.busiestDay)
    }

    @Test
    fun `media mix classifies video sources, ugoira, gifs and galleries and features each format's most opened post`() {
        val inputs = WrappedInputs()
        val iwara = post("iw", SourceKey.IWARA, null).copy(isVideo = true)
        val rule34Video = post("rv", SourceKey.RULE34VIDEO, null).copy(isVideo = true)
        val rule34Gen = post("rg", SourceKey.RULE34GEN, null).copy(isVideo = true)
        val ugoira = post("ug", SourceKey.PIXIV, ImageRef("https://x.test/ug.zip", null, "image/ugoira"))
        val gif = post("gf", SourceKey.AIBOORU, ImageRef("https://x.test/gf.gif", null, "image/gif"))
        val gallery = still("gal", SourceKey.HITOMI).copy(mediaCount = 12)
        val first = still("s1")
        val second = still("s2")
        val saves = listOf(iwara, rule34Video, rule34Gen, ugoira, gif, gallery, first, second).mapIndexed { i, post -> post to at(2, i + 1) }
        inputs.save("c1", *saves.toTypedArray())
        inputs.statistics = LifetimeStatistics(
            codexStatistics = mapOf(
                "c1" to CodexStatistics(
                    posts = mapOf(
                        statisticsPostKey(rule34Video.id) to CodexPostStatistics(opens = 5L),
                        statisticsPostKey(second.id) to CodexPostStatistics(imageMs = 1_000L),
                    ),
                ),
            ),
        )

        val recap = inputs.build()
        val mix = recap.slide<WrappedSlide.MediaMix>()!!

        assertEquals(
            listOf(PostFormat.STILL to 2, PostFormat.VIDEO to 3, PostFormat.ANIMATED to 2, PostFormat.GALLERY to 1),
            mix.formats.map { it.format to it.count },
        )
        assertEquals(listOf(25, 38, 25, 13), mix.formats.map { it.percentage })
        assertEquals(12, mix.totalGalleryPages)
        assertEquals(rule34Video, mix.formats.single { it.format == PostFormat.VIDEO }.topPost.post)
        assertEquals(second, mix.formats.single { it.format == PostFormat.STILL }.topPost.post)
        assertEquals(listOf(second, first), recap.slide<WrappedSlide.Cover>()!!.stillCoverPosts)
        assertEquals(listOf(second, first), recap.slide<WrappedSlide.Summary>()!!.artPosts)
    }

    @Test
    fun `time needs foreground time and is labelled partial with legacy totals, since a late first date, and full otherwise`() {
        val inputs = WrappedInputs()
        assertNull(inputs.build().slide<WrappedSlide.Time>())

        inputs.statistics = LifetimeStatistics(activity = DailyActivity(totalForegroundMs = 1_000L, appOpenCount = 4L))
        inputs.undated = true
        inputs.firstDated = LocalDate.of(YEAR, 11, 2)
        assertEquals(WrappedCoverage.PartialYear, inputs.build().slide<WrappedSlide.Time>()!!.coverage)

        inputs.undated = false
        assertEquals(WrappedCoverage.Since(LocalDate.of(YEAR, 11, 2)), inputs.build().slide<WrappedSlide.Time>()!!.coverage)

        inputs.firstDated = LocalDate.of(YEAR, 1, 15)
        assertEquals(WrappedCoverage.FullYear, inputs.build().slide<WrappedSlide.Time>()!!.coverage)

        inputs.statistics = LifetimeStatistics(activity = DailyActivity(watchedPostCount = 2L))
        assertNull(inputs.build().slide<WrappedSlide.Time>())
    }

    @Test
    fun `rhythm counts unique saves per month and the longest daily streak from partial history`() {
        val inputs = WrappedInputs()
        val repeat = still("p2")
        inputs.save("c1", still("p1") to at(1, 5), repeat to at(3, 3), still("p3") to at(3, 3), still("p4") to at(3, 20))
        inputs.save(LIKES_CODEX, repeat to at(8, 1))
        val day = DailyActivity(appOpenCount = 1L)
        val history = listOf(
            LocalDate.of(YEAR, 11, 2), LocalDate.of(YEAR, 11, 3), LocalDate.of(YEAR, 11, 4), LocalDate.of(YEAR, 11, 10),
            LocalDate.of(YEAR, 12, 1), LocalDate.of(YEAR, 12, 2),
        ).associateWith { day } + (LocalDate.of(YEAR, 11, 5) to DailyActivity())
        inputs.statistics = LifetimeStatistics(history = history)

        val rhythm = inputs.build().slide<WrappedSlide.ArchivingRhythm>()!!

        assertEquals(listOf(1, 0, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0), rhythm.monthlySaves)
        assertEquals(Month.MARCH, rhythm.busiestMonth)
        assertEquals(WrappedDayCount(LocalDate.of(YEAR, 3, 3), 2), rhythm.busiestDay)
        assertEquals(WrappedStreak(3), rhythm.longestStreak)
        assertTrue(rhythm.streakFromPartialDailyHistory)
    }

    @Test
    fun `a two day streak without saves leaves out the rhythm slide`() {
        val day = DailyActivity(totalForegroundMs = 5L)
        val inputs = WrappedInputs(statistics = LifetimeStatistics(history = mapOf(LocalDate.of(YEAR, 1, 1) to day, LocalDate.of(YEAR, 1, 2) to day)))

        assertNull(inputs.build().slide<WrappedSlide.ArchivingRhythm>())
    }

    @Test
    fun `top codex ranks watch time, then entries, then saves, and skips idle codices and Likes`() {
        val codices = listOf(codex("c1", "Alpha"), codex("c2", "Beta"), codex("c3", "Gamma"), codex("c4", "Delta"), codex(LIKES_CODEX, "Likes"))
        val inputs = WrappedInputs(codices = codices)
        val posts = (1..4).map { still("p$it") }
        inputs.save("c1", *posts.mapIndexed { i, post -> post to at(2, i + 1) }.toTypedArray())
        inputs.statistics = LifetimeStatistics(
            codexStatistics = mapOf(
                "c1" to CodexStatistics(watchingMs = 1_000L, posts = mapOf(statisticsPostKey(posts[0].id) to CodexPostStatistics(opens = 9L))),
                "c2" to CodexStatistics(watchingMs = 5_000L),
                LIKES_CODEX to CodexStatistics(watchingMs = 50_000L),
            ),
            codexEntryCounts = mapOf("c4" to 3L, LIKES_CODEX to 40L),
        )

        val slide = inputs.build().slide<WrappedSlide.TopCodex>()!!

        assertEquals("Beta", slide.top.name)
        assertEquals(listOf("Alpha", "Delta"), slide.runnersUp.map { it.name })
        val alpha = slide.runnersUp.first()
        assertEquals(4, alpha.savedInYear)
        assertEquals(9L, alpha.opens)
        assertEquals(listOf(posts[0], posts[3], posts[2]), alpha.coverPosts)
    }

    @Test
    fun `most revisited merges opens across every codex in this profile's statistics and keeps a thumbnail for posts gone from the library`() {
        val inputs = WrappedInputs(codices = listOf(codex("c1"), codex("c2")))
        val kept = still("a")
        val viewed = still("b")
        val gone = PostId(SourceKey.GELBOORU, "gone")
        inputs.save("c1", kept to at(2, 1), viewed to at(2, 2))
        inputs.statistics = LifetimeStatistics(
            thumbnails = mapOf(statisticsPostKey(gone) to "/thumbs/gone.jpg"),
            codexStatistics = mapOf(
                "c1" to CodexStatistics(
                    posts = mapOf(
                        statisticsPostKey(kept.id) to CodexPostStatistics(opens = 2L, videoMs = 100L),
                        statisticsPostKey(viewed.id) to CodexPostStatistics(imageMs = 50L),
                    ),
                ),
                "c2" to CodexStatistics(
                    posts = mapOf(
                        statisticsPostKey(kept.id) to CodexPostStatistics(opens = 3L),
                        statisticsPostKey(gone) to CodexPostStatistics(label = "Gone post", opens = 4L),
                    ),
                ),
            ),
        )

        val revisited = inputs.build().slide<WrappedSlide.MostRevisited>()!!.posts

        assertEquals(listOf(statisticsPostKey(kept.id), statisticsPostKey(gone), statisticsPostKey(viewed.id)), revisited.map { it.featured.key })
        assertEquals(5L to 100L, revisited[0].opens to revisited[0].viewingMs)
        assertEquals(kept, revisited[0].featured.post)
        assertNull(revisited[1].featured.post)
        assertEquals("/thumbs/gone.jpg", revisited[1].featured.fallbackThumbnailPath)
        assertEquals("Gone post", revisited[1].featured.label)
    }

    @Test
    fun `a codex deleted mid-year keeps its snapshotted name in top codex and its posts in most revisited`() {
        val inputs = WrappedInputs(codices = listOf(codex("c1", "Alive")))
        val kept = still("a")
        val gone = PostId(SourceKey.GELBOORU, "gone")
        inputs.save("c1", kept to at(3, 1))
        inputs.statistics = LifetimeStatistics(
            codexStatistics = mapOf(
                "c1" to CodexStatistics(watchingMs = 1_000L),
                "profile_codex_profile-main_old" to CodexStatistics(
                    watchingMs = 9_000L,
                    name = "Old Favorites",
                    posts = mapOf(
                        statisticsPostKey(kept.id) to CodexPostStatistics(opens = 6L),
                        statisticsPostKey(gone) to CodexPostStatistics(label = "Gone", opens = 2L),
                    ),
                ),
                "system:saved" to CodexStatistics(watchingMs = 90_000L),
                LIKES_CODEX to CodexStatistics(watchingMs = 80_000L),
            ),
        )

        val recap = inputs.build()
        val top = recap.slide<WrappedSlide.TopCodex>()!!
        val revisited = recap.slide<WrappedSlide.MostRevisited>()!!.posts

        assertEquals("Old Favorites", top.top.name)
        assertEquals(8L, top.top.opens)
        assertEquals(listOf(kept), top.top.coverPosts)
        assertEquals(listOf("Alive"), top.runnersUp.map { it.name })
        assertEquals(listOf(statisticsPostKey(kept.id), statisticsPostKey(gone)), revisited.map { it.featured.key })
        assertEquals("Old Favorites", recap.slide<WrappedSlide.Summary>()!!.topCodexName)
    }

    @Test
    fun `a deleted codex known only by its open count still competes for top codex`() {
        val inputs = WrappedInputs(codices = listOf(codex("c1", "Alive")))
        inputs.statistics = LifetimeStatistics(
            codexStatistics = mapOf("c1" to CodexStatistics(watchingMs = 0L)),
            codexEntryCounts = mapOf("c1" to 1L, "profile_codex_profile-main_old" to 5L, LIKES_CODEX to 50L, "system:saved" to 40L),
        )

        val top = inputs.build().slide<WrappedSlide.TopCodex>()!!

        assertEquals("profile_codex_profile-main_old", top.top.codexId)
        assertEquals("Deleted Codex", top.top.name)
        assertEquals(listOf("Alive"), top.runnersUp.map { it.name })
    }

    @Test
    fun `manga and anime are separate slides on the primary profile`() {
        val inputs = WrappedInputs(
            series = listOf(
                seriesActivity("custom_mihon_1", "/m/a", "Alpha", listOf("Action", "Drama"), listOf(at(1, 1), at(1, 2), at(1, 3))),
                seriesActivity("custom_mihon_1", "/m/b", "Beta", listOf("action", "Comedy"), listOf(at(2, 1))),
                seriesActivity("custom_aniyomi_2", "/a/x", "Xeno", listOf("Action"), listOf(at(3, 1), at(3, 2)), lengthMs = 1_440_000L),
            ),
        )

        val recap = inputs.build()
        val (manga, anime) = recap.slides.filterIsInstance<WrappedSlide.SeriesHistory>()

        assertEquals(SeriesKind.MANGA, manga.kind)
        assertEquals(4 to 2, manga.entriesRead to manga.seriesCount)
        assertEquals("Alpha", manga.hero.series.title)
        assertEquals(listOf("Beta"), manga.runnersUp.map { it.series.title })
        assertEquals(listOf("Action", "Comedy", "Drama"), manga.topGenres)
        assertNull(manga.timeMs)
        assertNull(manga.estimatedTimeMs)
        assertEquals(false, manga.sharedAcrossProfiles)
        assertEquals(SeriesKind.ANIME, anime.kind)
        assertEquals(2, anime.entriesRead)
        assertEquals(2_880_000L, anime.estimatedTimeMs)
        assertEquals(4 to 2, recap.slide<WrappedSlide.Summary>()!!.let { it.chaptersRead to it.episodesWatched })
    }

    @Test
    fun `anime estimated watch time ignores oversized corrupted episode lengths without overflowing`() {
        val inputs = WrappedInputs(
            series = listOf(
                seriesActivity("custom_aniyomi_2", "/a/valid", "Valid", emptyList(), listOf(at(3, 1)), lengthMs = 1_440_000L),
                seriesActivity("custom_aniyomi_2", "/a/bad", "Corrupt", emptyList(), listOf(at(3, 2)), lengthMs = Long.MAX_VALUE),
            ),
        )

        val anime = inputs.build().slides.filterIsInstance<WrappedSlide.SeriesHistory>().single()

        assertEquals(1_440_000L, anime.estimatedTimeMs)
    }

    @Test
    fun `series history keeps up to ten entries and sources slide ranks providers with top posts`() {
        val inputs = WrappedInputs(
            statistics = LifetimeStatistics(watchedBySource = mapOf(SourceKey.PIXIV to 50L, SourceKey.GELBOORU to 10L)),
            series = (1..12).map { index ->
                seriesActivity("custom_mihon_1", "/m/$index", "Series $index", emptyList(), (1..(13 - index)).map { at(1, it) })
            },
        )
        val pixivTop = still("p1", SourceKey.PIXIV)
        val gelTop = still("g1", SourceKey.GELBOORU)
        inputs.save("c1", pixivTop to at(3, 1), gelTop to at(3, 2))

        val recap = inputs.build()
        val manga = recap.slides.filterIsInstance<WrappedSlide.SeriesHistory>().single()
        val sources = recap.slide<WrappedSlide.Sources>()!!

        assertEquals(9, manga.runnersUp.size)
        assertEquals(listOf(SourceKey.PIXIV, SourceKey.GELBOORU), sources.watchedSources.map(WrappedSourceCount::source))
        assertEquals(listOf(SourceKey.PIXIV, SourceKey.GELBOORU), sources.topPostsBySource.map(WrappedSourceHighlight::source))
        assertEquals(pixivTop, sources.topPostsBySource.first().topPost.post)
    }

    @Test
    fun `saturated watched counts never overflow source rankings or hide watched rows`() {
        val inputs = WrappedInputs(
            statistics = LifetimeStatistics(
                watchedBySource = mapOf(SourceKey.PIXIV to Long.MAX_VALUE, SourceKey.GELBOORU to Long.MAX_VALUE),
            ),
        )
        inputs.save("c1", still("p1", SourceKey.PIXIV) to at(3, 1), still("g1", SourceKey.GELBOORU) to at(3, 2), still("g2", SourceKey.GELBOORU) to at(3, 3))

        val sources = inputs.build().slide<WrappedSlide.Sources>()!!

        assertEquals(listOf(SourceKey.GELBOORU, SourceKey.PIXIV), sources.watchedSources.map(WrappedSourceCount::source))
        assertEquals(listOf(50, 50), sources.watchedSources.map(WrappedSourceCount::percentage))
        assertEquals(listOf(SourceKey.GELBOORU, SourceKey.PIXIV), sources.topPostsBySource.map(WrappedSourceHighlight::source))
    }

    @Test
    fun `another profile sees shared series only for the kind it spent time on`() {
        val inputs = WrappedInputs(
            isPrimary = false,
            statistics = LifetimeStatistics(activity = DailyActivity(animeMs = 5_000L)),
            series = listOf(
                seriesActivity("custom_mihon_1", "/m/a", "Alpha", emptyList(), listOf(at(1, 1))),
                seriesActivity("custom_aniyomi_2", "/a/x", "Xeno", emptyList(), listOf(at(3, 1))),
            ),
        )

        val recap = inputs.build()
        val anime = recap.slides.filterIsInstance<WrappedSlide.SeriesHistory>().single()

        assertEquals(SeriesKind.ANIME, anime.kind)
        assertEquals(5_000L, anime.timeMs)
        assertTrue(anime.sharedAcrossProfiles)
        assertEquals(0, recap.slide<WrappedSlide.Summary>()!!.chaptersRead)
        assertEquals(LocalDate.of(YEAR, 3, 1), recap.slide<WrappedSlide.Cover>()!!.firstActiveDate)
    }

    @Test
    fun `the summary carries the top codex, tags, creator and saved source`() {
        val inputs = WrappedInputs(statistics = LifetimeStatistics(watchedBySource = mapOf(SourceKey.PIXIV to 9L)))
        val posts = (1..3).map { still("p$it", tags = listOf("forest", "river")).byArtist("Ink") }
        inputs.save("c1", *posts.map { it to at(5, 1) }.toTypedArray())

        val summary = inputs.build().slide<WrappedSlide.Summary>()!!

        assertEquals("Main", summary.topCodexName)
        assertEquals(listOf("forest", "river"), summary.topTags)
        assertEquals("Ink", summary.topCreator)
        assertEquals(SourceKey.GELBOORU, summary.topSource)
        assertNotNull(summary.artPosts.firstOrNull())
    }

    @Test
    fun `the seasonal card shows in december and in january only for a year with data (ADR 0242)`() {
        assertEquals(
            WrappedEntryPlacement.SeasonalTop(2026, listOf(2026, 2025)),
            wrappedEntryPlacement(LocalDate.of(2026, 12, 5), listOf(2026, 2025)),
        )
        assertEquals(WrappedEntryPlacement.SeasonalTop(2026, listOf(2026)), wrappedEntryPlacement(LocalDate.of(2027, 1, 10), listOf(2026)))
        assertEquals(WrappedEntryPlacement.QuietBottom(listOf(2027)), wrappedEntryPlacement(LocalDate.of(2027, 1, 10), listOf(2027)))
        assertEquals(WrappedEntryPlacement.QuietBottom(listOf(2025)), wrappedEntryPlacement(LocalDate.of(2026, 12, 5), listOf(2025)))
        assertEquals(WrappedEntryPlacement.QuietBottom(listOf(2026)), wrappedEntryPlacement(LocalDate.of(2026, 6, 1), listOf(2026)))
        assertEquals(WrappedEntryPlacement.Hidden, wrappedEntryPlacement(LocalDate.of(2026, 12, 5), emptyList()))
    }

    @Test
    fun `available years combine stats, saves, likes and optionally series reads, newest first`() {
        val years = { includeSeries: Boolean ->
            wrappedAvailableYears(
                statsYears = listOf(2026),
                saveTimestamps = listOf(at(3, 1, year = 2024), at(4, 1, year = 2026)),
                likeTimestamps = listOf(at(1, 1, year = 2025)),
                seriesReadTimestamps = listOf(at(1, 1, year = 2023)),
                includeSeriesYears = includeSeries,
                zoneId = ZoneOffset.UTC,
            )
        }

        assertEquals(listOf(2026, 2025, 2024), years(false))
        assertEquals(listOf(2026, 2025, 2024, 2023), years(true))
    }
}
