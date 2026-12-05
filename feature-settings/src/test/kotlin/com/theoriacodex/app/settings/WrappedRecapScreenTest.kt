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
import com.theoriacodex.app.statistics.WrappedSourceContrast
import com.theoriacodex.app.statistics.WrappedStreak
import com.theoriacodex.app.statistics.WrappedTag
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.viewer.encodeViewerPostId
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
            "Your year in Theoria", "Time in Theoria", "Saving rhythm", "What you archived", "Media mix",
            "Most-visited Codex", "Most revisited", "Tags & creators", "Series · Manga & Manhwa", "Compare 2026",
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
        compose.onNodeWithText("Saving rhythm").assertExists()
        compose.onNodeWithText("Time in Theoria").assertDoesNotExist()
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
    fun `a most revisited post opens in the viewer`() {
        val opened = mutableListOf<PostId>()
        show(recap(), onOpenPost = { opened += it })
        compose.onNodeWithTag("wrapped-progress-6").performClick()
        compose.onNodeWithText("Evening harbor").performClick()
        assertEquals(listOf(post("revisit").id), opened)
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
        onOpenPost: (PostId) -> Unit = {},
        onCompareYear: (Int) -> Unit = {},
    ) {
        compose.setContent {
            MaterialTheme {
                val environment = rememberFeedCardEnvironment(null, emptySet(), emptyMap(), FeedDurations.NONE, null)
                WrappedRecapScreen(recap, environment, onOpenPost, onCompareYear, onBack = {})
            }
        }
    }

    private fun post(id: String): Post = testPost(SourceKey.GELBOORU, id)

    private fun featured(id: String, label: String? = null) =
        post(id).let { WrappedFeaturedPost(encodeViewerPostId(it.id), it, null, label) }

    private fun recap(coverage: WrappedCoverage = WrappedCoverage.FullYear): WrappedRecap {
        val stills = (1..6).map { post("still-$it") }
        val codex = WrappedCodexHighlight("c1", "Landscapes", 3_600_000L, 12L, 4L, 30, stills.take(3))
        val manga = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/s/1"), "Harbor Lights", genres = listOf("Drama"))
        return WrappedRecap(
            profileId = "p",
            profileName = "Main",
            year = 2026,
            slides = listOf(
                WrappedSlide.Cover(2026, "Main", stills, LocalDate.of(2026, 2, 3), LocalDate.of(2026, 12, 1), 1_248),
                WrappedSlide.Time(7_200_000L, 40L, 1_000_000L, 4_000_000L, 1_200_000L, 500_000L, 500_000L, 320L, 85L, coverage),
                WrappedSlide.Rhythm(
                    List(12) { it * 3 }, Month.DECEMBER, WrappedDayCount(LocalDate.of(2026, 3, 14), 38),
                    WrappedStreak(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 13), 12), streakFromPartialDailyHistory = true,
                ),
                WrappedSlide.Archiving(1_248, 300, 3, WrappedBookends(featured("first"), LocalDate.of(2026, 2, 3), featured("last"), LocalDate.of(2026, 12, 1))),
                WrappedSlide.MediaMix(listOf(WrappedFormatShare(PostFormat.STILL, 1_248, 100, featured("mix", "Quiet shore"))), totalGalleryPages = 0),
                WrappedSlide.TopCodex(codex, listOf(codex.copy(codexId = "c2", name = "Portraits", watchingMs = 600_000L))),
                WrappedSlide.MostRevisited(listOf(WrappedRevisitedPost(featured("revisit", "Evening harbor"), 14L, 900_000L))),
                WrappedSlide.Tags(
                    listOf(WrappedTag("seascape", SourceKey.GELBOORU, 40)), WrappedCreator("ink_painter", 18),
                    WrappedSourceContrast(SourceKey.PIXIV, SourceKey.GELBOORU), listOf(WrappedQuarterTag(1, "seascape", 9)),
                ),
                WrappedSlide.SeriesHistory(SeriesKind.MANGA, 120, 4, WrappedSeriesHighlight(manga, 80), emptyList(), listOf("Drama"), null, false),
                WrappedSlide.Summary(
                    2026, "Main", stills.take(4), 1_248, 300, 7_200_000L, 320L, 120, 0,
                    "Landscapes", listOf("seascape"), "ink_painter", SourceKey.GELBOORU,
                ),
            ),
        )
    }
}
