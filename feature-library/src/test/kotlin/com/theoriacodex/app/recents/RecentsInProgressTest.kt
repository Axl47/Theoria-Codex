package com.theoriacodex.app.recents

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.resume.InProgressItem
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.RecentActivityEntry
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RecentsInProgressTest {
    @get:Rule val compose = createComposeRule()

    private val post = RecentPostEntry(testPost(title = "Half read", mediaCount = 8), 100L, ViewerStreamSource.SEARCH, null, maxViewedMediaNumber = 5)
    private val gallery = InProgressItem.Gallery(post, 5, 100L)
    private val episode = InProgressItem.Chapter(
        ResumableSeries(
            StoredSeries(Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/s"), "Show")),
            emptyList(),
            StoredSeriesEntry(SeriesEntry("/e/1", "Episode 1"), 0, 0L, position = 62_000L, length = 1_440_000L),
            90L,
        ),
        "m",
    )
    private val resumed = mutableListOf<InProgressItem>()
    private val hidden = mutableListOf<InProgressItem>()

    @Test
    fun `All lists saved places with resume and hide, without repeating the post in the timeline`() {
        show(listOf(gallery, episode))

        compose.onNodeWithText("In progress").assertExists()
        compose.onNodeWithText("Page 5 of 8").assertExists()
        compose.onNodeWithText("Episode 1 · 1:02 / 24:00").assertExists()
        compose.onNodeWithTag(searchCardTestTag(post.post.id)).assertDoesNotExist()
        compose.onNodeWithText("Show").performClick()
        compose.onNodeWithContentDescription("Hide Half read").performClick()

        assertEquals(listOf<InProgressItem>(episode), resumed)
        assertEquals(listOf<InProgressItem>(gallery), hidden)
    }

    @Test
    fun `the list follows the section filter`() {
        show(listOf(gallery))

        compose.onNodeWithContentDescription("Filter History by section").performClick()
        compose.onNodeWithText("Watched").performClick()

        compose.onNodeWithText("In progress").assertDoesNotExist()
        compose.onNodeWithTag(searchCardTestTag(post.post.id)).assertExists()
    }

    @Test
    fun `an empty History with only a saved series place still lists it`() {
        show(listOf(episode), posts = emptyList())

        compose.onNodeWithText("Show").assertExists()
        compose.onNodeWithText("No history").assertDoesNotExist()
    }

    @Test
    fun `the source filter applies before the list is cut short`() {
        val others = List(IN_PROGRESS_LIMIT) { episode }

        assertEquals(listOf<InProgressItem>(gallery), (others + gallery).shownFor(gallery.source))
        assertEquals(others, (others + gallery).shownFor(null))
    }

    private fun show(items: List<InProgressItem>, posts: List<RecentPostEntry> = listOf(post)) = compose.setContent {
        MaterialTheme {
            RecentsScreen(
                watchedPosts = posts, codexPosts = emptyList(), searches = emptyList(),
                activity = posts.map(RecentActivityEntry::Watched),
                onGoToSearch = {}, onOpenWatchedPost = { _, _ -> }, onOpenCodexPost = { _, _ -> }, onOpenSearch = {}, onClear = {},
                inProgress = RecentsInProgress(items, onResume = { resumed += it }, onHide = { hidden += it }),
            )
        }
    }
}
