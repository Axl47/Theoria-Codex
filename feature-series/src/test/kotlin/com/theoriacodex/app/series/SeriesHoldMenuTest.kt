package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.testing.countCompositions
import com.theoriacodex.data.repository.CheckProgress
import com.theoriacodex.data.repository.DownloadChoice
import com.theoriacodex.data.repository.FollowedCheck
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class SeriesHoldMenuTest {
    @get:Rule val compose = createComposeRule()

    private val own = FakeSeriesSource(SeriesKind.MANGA.extensionSourceKey(1).toString(), "Ink Harbor", "en", count = 1)
    private val other = FakeSeriesSource(SeriesKind.MANGA.extensionSourceKey(2).toString(), "Paper Moon", "en", count = 1)
    private val followed = FollowedSeries(Series(SeriesId(own.key, "/tide"), "Tide Atlas"), unreadCount = 1, started = true)

    @Test
    fun theHoldMenuOffersThePageOverflowActionsPlusDownload() {
        val entries = listOf(entry("/1", read = true), entry("/2", read = false))
        val overflow = SeriesPageState(stored = StoredSeries(followed.series, followed = true), entries = entries, refreshing = false).actions(canSwitchSource = true).items
        assertEquals(overflow, followed.actions(listOf(own, other), checking = false).items)

        val downloads = mutableListOf<Pair<SeriesId, DownloadChoice>>()
        val viewModel = SeriesTabViewModel(StubSeriesRepository(listOf(followed)), { listOf(own, other) }, download = { id, choice -> downloads += id to choice }) { _, _ -> NOTHING_CHECKED }
        compose.setContent {
            MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}, switchSource = { error("not opened") }) }
        }
        compose.onNodeWithText(followed.series.title).performTouchInput { longClick() }

        (overflow.map { it.label } + DOWNLOAD).forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText(DOWNLOAD).performClick()
        compose.onNodeWithText("All unread").performClick()
        compose.waitForIdle()
        assertEquals(listOf(followed.series.id to DownloadChoice.ALL_UNREAD), downloads)
    }

    @Test
    fun theAnimeHoldMenuDownloadsUnwatchedEpisodes() {
        val source = FakeSeriesSource(SeriesKind.ANIME.extensionSourceKey(1).toString(), "Tide Cinema", "en", count = 1)
        val anime = FollowedSeries(Series(SeriesId(source.key, "/tide"), "Tide Reels"), unreadCount = 1, started = true)
        val downloads = mutableListOf<Pair<SeriesId, DownloadChoice>>()
        val viewModel = SeriesTabViewModel(StubSeriesRepository(listOf(anime)), { listOf(source) }, download = { id, choice -> downloads += id to choice }) { _, _ -> NOTHING_CHECKED }
        compose.setContent {
            MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}, switchSource = { error("not opened") }) }
        }
        compose.onNodeWithText(anime.series.title).performTouchInput { longClick() }
        compose.onNodeWithText(DOWNLOAD).performClick()
        compose.onNodeWithText("Next 5 unwatched").assertIsDisplayed()
        compose.onNodeWithText("All unwatched").performClick()
        compose.waitForIdle()
        assertEquals(listOf(anime.series.id to DownloadChoice.ALL_UNREAD), downloads)
    }

    @Test
    fun checkProgressRecomposesNoFollowedCoverOnceTheCheckHasStarted_adr_0216() {
        countCompositions { counter ->
            val shelf = List(4) { FollowedSeries(Series(SeriesId(own.key, "/s$it"), "Series $it"), unreadCount = 1) }
            var progress: (CheckProgress) -> Unit = {}
            val finish = CompletableDeferred<FollowedCheck>()
            val viewModel = SeriesTabViewModel(StubSeriesRepository(shelf), { listOf(own, other) }) { _, onProgress ->
                progress = onProgress
                finish.await()
            }
            compose.setContent { MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}) } }
            compose.onNodeWithText("Series 3").assertIsDisplayed()

            counter.reset()
            compose.runOnIdle { viewModel.refresh() }
            compose.waitForIdle()
            assertEquals("covers whose Refresh the check disabled", shelf.size, counter.count(HELD_SERIES_CARD))

            counter.reset()
            (1..3).forEach { done ->
                compose.runOnIdle { progress(CheckProgress(done, shelf.size)) }
                compose.waitForIdle()
            }
            compose.onNodeWithText("3 of 4 series checked").assertIsDisplayed()
            assertEquals("covers recomposed by progress ticks", 0, counter.count(HELD_SERIES_CARD))
            finish.complete(NOTHING_CHECKED)
        }
    }

    private fun entry(address: String, read: Boolean) =
        StoredSeriesEntry(SeriesEntry(address, address), sourceOrder = 0, firstSeenAtEpochMs = 0, read = read)
}

private const val HELD_SERIES_CARD = "com.theoriacodex.app.series.HeldSeriesCard"

internal val NO_HOLD = SeriesHold(
    actions = { it.actions(null, checking = false) },
    canDownload = { false },
    onMarkAllRead = { _, _ -> },
    onRefresh = {},
    onDownload = { _, _ -> },
    shelves = NoSeriesShelves,
    shelfTools = ShelfTools({}, { _, _, _ -> }, {}),
)
