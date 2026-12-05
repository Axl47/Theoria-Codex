package com.theoriacodex.app.settings

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.theoriacodex.app.media.PostFormat
import com.theoriacodex.app.statistics.WrappedBookends
import com.theoriacodex.app.statistics.WrappedCodexHighlight
import com.theoriacodex.app.statistics.WrappedCoverage
import com.theoriacodex.app.statistics.WrappedCreator
import com.theoriacodex.app.statistics.WrappedDayCount
import com.theoriacodex.app.statistics.WrappedFeaturedPost
import com.theoriacodex.app.statistics.WrappedFormatShare
import com.theoriacodex.app.statistics.WrappedQuarterTag
import com.theoriacodex.app.statistics.WrappedRecap
import com.theoriacodex.app.statistics.WrappedRevisitedPost
import com.theoriacodex.app.statistics.WrappedSeriesHighlight
import com.theoriacodex.app.statistics.WrappedSlide
import com.theoriacodex.app.statistics.WrappedSourceCount
import com.theoriacodex.app.statistics.WrappedSourceHighlight
import com.theoriacodex.app.statistics.WrappedStreak
import com.theoriacodex.app.statistics.WrappedTag
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.viewer.encodeViewerPostId
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import java.time.LocalDate
import java.time.Month
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WrappedRecapScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `the cover shows the year, profile and archived count`() {
        show(recap())
        compose.onNodeWithText("2026").assertExists()
        compose.onNodeWithText("Your year in Theoria").assertExists()
        compose.onNodeWithText("Main").assertExists()
        compose.onNodeWithText("1,248 posts archived").assertExists()
    }

    @Test
    fun `next, back and progress segments move through every slide`() {
        val recap = recap()
        show(recap)
        val titles = listOf(
            "Your year in Theoria", "Time in Theoria", "Saving rhythm & archive", "Media mix",
            "Most-visited Codex", "Most revisited", "Top sources", "Tags & creators", "Series · Manga & Manhwa", "Compare 2026",
        )
        assertEquals(recap.slides.size, titles.size)
        titles.forEachIndexed { index, title ->
            compose.onNodeWithText("${index + 1} / ${titles.size}").assertExists()
            compose.onNodeWithText(title).assertExists()
            if (index < titles.lastIndex) compose.onNodeWithText("Next").performClick()
        }
        compose.onNodeWithText("Next").assertIsNotEnabled()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Series · Manga & Manhwa").assertExists()
        compose.onNodeWithTag("wrapped-progress-0").performClick()
        compose.onNodeWithText("Your year in Theoria").assertExists()
        compose.onNodeWithText("Back").assertIsNotEnabled()
    }

    @Test
    fun `edge taps step through slides without blocking swipes that start at the edge`() {
        show(recap())
        val deck = compose.onNodeWithTag(WRAPPED_DECK_TAG)
        deck.performTouchInput { click(Offset(right - 2f, centerY)) }
        compose.onNodeWithText("2 / 10").assertExists()
        deck.performTouchInput { click(Offset(left + 2f, centerY)) }
        compose.onNodeWithText("1 / 10").assertExists()
        deck.performTouchInput { swipeLeft(startX = right - 2f, endX = left) }
        compose.onNodeWithText("2 / 10").assertExists()
    }

    @Test
    fun `absent conditional slides are left out of the deck`() {
        val full = recap()
        show(full.copy(slides = full.slides.filterNot { it is WrappedSlide.Time || it is WrappedSlide.SeriesHistory }))
        compose.onNodeWithText("1 / 8").assertExists()
        repeat(7) { compose.onNodeWithText("Next").performClick() }
        compose.onNodeWithText("8 / 8").assertExists()
        compose.onNodeWithText("Compare 2026").assertExists()
        compose.onNodeWithTag("wrapped-progress-1").performClick()
        compose.onNodeWithText("Saving rhythm & archive").assertExists()
        compose.onNodeWithText("Time in Theoria").assertDoesNotExist()
    }

    @Test
    fun `tapping a month bar updates the displayed month save count`() {
        show(recap())
        compose.onNodeWithTag("wrapped-progress-2").performClick()
        compose.onNodeWithText("Busiest in December").assertExists()
        compose.onNodeWithText("33 saves").assertExists()

        compose.onNodeWithTag("wrapped-month-4").performClick()
        compose.onNodeWithText("April").assertExists()
        compose.onNodeWithText("9 saves").assertExists()
    }

    @Test
    fun `codex accordion switches expanded details when tapping another codex`() {
        show(recap())
        compose.onNodeWithTag("wrapped-progress-4").performClick()
        compose.onNodeWithText("1h 00m watched · 12 opens · 30 added").assertExists()

        compose.onNodeWithText("Portraits").performClick()
        compose.onNodeWithText("10m watched · 4 opens · 7 added").assertExists()
        compose.onNodeWithText("1h 00m watched · 12 opens · 30 added").assertDoesNotExist()
    }

    @Test
    fun `time coverage is labelled honestly`() {
        show(recap(coverage = WrappedCoverage.PartialYear))
        compose.onNodeWithTag("wrapped-progress-1").performClick()
        compose.onNodeWithText("Partial year").assertExists()
    }

    @Test
    fun `a late first dated day reads as since that date`() {
        show(recap(coverage = WrappedCoverage.Since(LocalDate.of(2026, 11, 2))))
        compose.onNodeWithTag("wrapped-progress-1").performClick()
        compose.onNodeWithText("Since November 2").assertExists()
        compose.onNodeWithText("Partial year").assertDoesNotExist()
    }

    @Test
    fun `the summary hides artwork and compares its year`() {
        val compared = mutableListOf<Int>()
        val recap = recap()
        show(recap, onCompareYear = { compared += it })
        compose.onNodeWithTag("wrapped-progress-${recap.slides.lastIndex}").performClick()
        compose.onNodeWithTag(SUMMARY_ART_TAG).assertExists()
        compose.onNodeWithText("Hide artwork").performScrollTo().performClick()
        compose.onNodeWithTag(SUMMARY_ART_TAG).assertDoesNotExist()
        compose.onNodeWithText("Show artwork").assertExists()
        compose.onNodeWithText("Compare 2026").performScrollTo().performClick()
        assertEquals(listOf(2026), compared)
    }

    @Test
    fun `most revisited opens the whole list at the tapped post and tags opens the top creator with month ranges`() {
        val openedLists = mutableListOf<Pair<List<PostId>, Int>>()
        val openedCreators = mutableListOf<CreatorProfile>()
        show(recap(), onOpenPosts = { ids, index -> openedLists += ids to index }, onOpenCreator = { openedCreators += it })
        compose.onNodeWithTag("wrapped-progress-5").performClick()
        compose.onNodeWithText("#2  Morning mist").performClick()
        assertEquals(listOf(listOf(post("revisit").id, post("revisit-2").id) to 1), openedLists)

        compose.onNodeWithTag("wrapped-progress-7").performClick()
        compose.onNodeWithText("Jan–Mar").assertExists()
        compose.onNodeWithText("ink_painter").performClick()
        assertEquals(listOf(CreatorProfile(SourceKey.GELBOORU, "ink_painter", uploadsQuery = "ink_painter")), openedCreators)
    }

    @Test
    fun `top creator card does not trigger click when creator source is unsupported`() {
        val openedCreators = mutableListOf<CreatorProfile>()
        show(recap(), onOpenCreator = { openedCreators += it }, canOpenCreator = { false })
        compose.onNodeWithTag("wrapped-progress-7").performClick()
        compose.onNodeWithText("ink_painter").performClick()
        assertEquals(emptyList<CreatorProfile>(), openedCreators)
    }

    @Test
    fun `anime slide shows estimated watch time when tracked time is absent`() {
        val anime = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_2"), "/a/1"), "Starlight")
        val slide = WrappedSlide.SeriesHistory(
            SeriesKind.ANIME, 4, 1, WrappedSeriesHighlight(anime, 4), emptyList(), emptyList(),
            timeMs = null, estimatedTimeMs = 5_760_000L, sharedAcrossProfiles = false,
        )
        show(WrappedRecap("p", "Main", 2026, listOf(slide)))
        compose.onNodeWithText("~1h 36m").assertExists()
        compose.onNodeWithText("Est. watch time").assertExists()
    }

    @Test
    fun `seasonal banner and quiet row open their years`() {
        val opened = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                Column {
                    SeasonalWrappedBannerCard(2026, "Ready to look back", listOf(post("a"), post("b")), onOpen = { opened += 2026 })
                    QuietWrappedRow(listOf(2025, 2024), onOpenYear = { opened += it })
                }
            }
        }
        compose.onNodeWithText("Your 2026 in Theoria").performClick()
        compose.onNodeWithText("Yearly recaps").assertExists()
        compose.onNodeWithText("2024").performClick()
        assertEquals(listOf(2026, 2024), opened)
    }

    private fun show(
        recap: WrappedRecap,
        onOpenPosts: (List<PostId>, Int) -> Unit = { _, _ -> },
        onOpenCreator: (CreatorProfile) -> Unit = {},
        canOpenCreator: (CreatorProfile) -> Boolean = { true },
        onCompareYear: (Int) -> Unit = {},
    ) {
        compose.setContent {
            MaterialTheme {
                val environment = rememberFeedCardEnvironment(null, emptySet(), emptyMap(), FeedDurations.NONE, null)
                WrappedRecapScreen(recap, environment, onOpenPosts, onOpenCreator, onCompareYear, onBack = {}, canOpenCreator = canOpenCreator)
            }
        }
    }

    private fun post(id: String): Post = testPost(SourceKey.GELBOORU, id)

    private fun featured(id: String, label: String? = null) =
        post(id).let { WrappedFeaturedPost(encodeViewerPostId(it.id), it, null, label) }

    private fun recap(coverage: WrappedCoverage = WrappedCoverage.FullYear): WrappedRecap {
        val stills = (1..6).map { post("still-$it") }
        val codex = WrappedCodexHighlight("c1", "Landscapes", 3_600_000L, 12L, 4L, 30, stills.take(3))
        val secondCodex = WrappedCodexHighlight("c2", "Portraits", 600_000L, 4L, 2L, 7, stills.drop(3))
        val manga = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/s/1"), "Harbor Lights", genres = listOf("Drama"))
        val creatorProfile = CreatorProfile(SourceKey.GELBOORU, "ink_painter", uploadsQuery = "ink_painter")
        return WrappedRecap(
            profileId = "p",
            profileName = "Main",
            year = 2026,
            slides = listOf(
                WrappedSlide.Cover(2026, "Main", stills, LocalDate.of(2026, 2, 3), LocalDate.of(2026, 12, 1), 1_248),
                WrappedSlide.Time(7_200_000L, 40L, 1_000_000L, 4_000_000L, 1_200_000L, 500_000L, 500_000L, 320L, 85L, coverage),
                WrappedSlide.ArchivingRhythm(
                    1_248, 300, 3,
                    WrappedBookends(featured("first"), LocalDate.of(2026, 2, 3), featured("last"), LocalDate.of(2026, 12, 1)),
                    List(12) { it * 3 }, Month.DECEMBER, WrappedDayCount(LocalDate.of(2026, 3, 14), 38),
                    WrappedStreak(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 13), 12), streakFromPartialDailyHistory = true,
                ),
                WrappedSlide.MediaMix(listOf(WrappedFormatShare(PostFormat.STILL, 1_248, 100, featured("mix", "Quiet shore"))), totalGalleryPages = 0),
                WrappedSlide.TopCodex(codex, listOf(secondCodex)),
                WrappedSlide.MostRevisited(
                    listOf(
                        WrappedRevisitedPost(featured("revisit", "Evening harbor"), 14L, 900_000L),
                        WrappedRevisitedPost(featured("revisit-2", "Morning mist"), 8L, 300_000L),
                    ),
                ),
                WrappedSlide.Sources(
                    watchedSources = listOf(WrappedSourceCount(SourceKey.PIXIV, 200L, 70), WrappedSourceCount(SourceKey.GELBOORU, 86L, 30)),
                    savedSources = listOf(WrappedSourceCount(SourceKey.GELBOORU, 900L, 75), WrappedSourceCount(SourceKey.PIXIV, 300L, 25)),
                    topPostsBySource = listOf(WrappedSourceHighlight(SourceKey.GELBOORU, featured("src-1", "Shore"), 900, 86L)),
                ),
                WrappedSlide.Tags(
                    listOf(WrappedTag("seascape", SourceKey.GELBOORU, 40)),
                    WrappedCreator("ink_painter", 18, SourceKey.GELBOORU, creatorProfile),
                    listOf(WrappedQuarterTag(1, "seascape", 9)),
                ),
                WrappedSlide.SeriesHistory(SeriesKind.MANGA, 120, 4, WrappedSeriesHighlight(manga, 80), emptyList(), listOf("Drama"), null, null, false),
                WrappedSlide.Summary(
                    2026, "Main", stills.take(4), 1_248, 300, 7_200_000L, 320L, 120, 0,
                    "Landscapes", listOf("seascape"), "ink_painter", SourceKey.GELBOORU,
                ),
            ),
        )
    }
}
