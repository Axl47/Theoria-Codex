package com.theoriacodex.app.journeys

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.DEVICE_WAITS_TAG
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerReadingModeJourneyTest : AppJourneyFixture() {
    override fun customizePost(index: Int, post: Post): Post {
        if (index != GALLERY) return post
        val pages = List(PAGES) { page -> solidImage("$index-$page", Color.HSVToColor(floatArrayOf(page * 360f / PAGES, 0.7f, 0.9f))) }
        return post.copy(preview = pages.first(), full = pages.first(), media = pages, mediaCount = PAGES)
    }

    @Test
    fun aGalleryChosenAsVerticalScrollsAsOneStripAndKeepsItsMode() {
        openGallery()
        activate(compose.onNodeWithContentDescription("Open media overview"))
        compose.onNodeWithText("Left to right").assertIsDisplayed()
        activate(compose.onNodeWithText("Vertical"))
        activate(compose.onNodeWithContentDescription("Close media overview"))
        waitFor("Viewer shows Page 1 after closing the media overview") { compose.onNodeWithContentDescription("Page 1").isDisplayed() }

        repeat(2) { compose.onRoot().performTouchInput { swipeUp(startY = centerY + height / 4f, endY = centerY - height / 4f) } }
        waitFor("Viewer controls are tucked away after scrolling down", timeoutMillis = 5_000) { !compose.onNodeWithContentDescription("Open media overview").isDisplayed() }
        compose.onNodeWithContentDescription("Page 1").assertDoesNotExist()
        compose.onRoot().performTouchInput { swipeDown(startY = centerY - height / 8f, endY = centerY + height / 8f) }
        waitFor("Viewer controls are back after scrolling up", timeoutMillis = 5_000) { compose.onNodeWithContentDescription("Open media overview").isDisplayed() }

        coldGraphRelaunch()
        showGallery()
        waitFor("Viewer strip page is shown after relaunch") { stripPageShown() }
        compose.onRoot().performTouchInput { swipeLeft(startX = width * 0.8f, endX = width * 0.2f) }
        waitFor("Viewer strip page is gone after swiping to the next post") { !stripPageShown() }
    }

    @Test
    fun choosingAPageInTheOverviewOpensItAndClosesTheOverview() {
        openGallery()
        activate(compose.onNodeWithContentDescription("Open media overview"))
        activate(compose.onNodeWithText("3"))
        waitFor("the chosen page is shown without the overview") {
            compose.onNodeWithContentDescription("Page 3 of $PAGES").isDisplayed() && compose.onNodeWithContentDescription("Open media overview").isDisplayed()
        }
    }

    @Test
    fun aTapOnTheEdgeOfAFeedGalleryTurnsItsPage() {
        openGallery()
        waitFor("the Viewer shows its controls") { controlsShown() }
        tapAt(CENTRE)
        waitFor("a centre tap hides the controls") { !controlsShown() }
        tapAt(RIGHT_EDGE)
        tapAt(RIGHT_EDGE)
        tapAt(LEFT_EDGE)
        tapAt(CENTRE)
        waitFor("two right taps and one left tap leave page 2") {
            compose.onNodeWithContentDescription("Page 2 of $PAGES").isDisplayed()
        }
    }

    @Test
    fun aFeedGalleryKeepsTwoPagesThroughARelaunch() {
        openGallery()
        showControlsInLandscape()
        activate(compose.onNodeWithContentDescription("Open media overview"))
        val spread = compose.onNodeWithText("Two pages")
        waitFor("landscape offers a gallery two pages") { spread.isDisplayed() }
        activate(spread)
        activate(compose.onNodeWithContentDescription("Close media overview"))
        waitFor("the first two pages are shown together") { pairShown() }

        coldGraphRelaunch()
        showGallery()
        showControlsInLandscape()
        waitFor("the pair is kept after a relaunch") { pairShown() }
    }

    @Test
    fun aTapOnAnEdgeThatStopsASlideshowStaysOnItsPage() {
        openGallery()
        listOf(RIGHT_EDGE, LEFT_EDGE).forEach { edge ->
            activate(compose.onNodeWithContentDescription("Start slideshow"))
            waitFor("the slideshow hides the controls") { !controlsShown() }
            tapAt(edge)
            waitFor("the tap stops the slideshow and shows the controls") { compose.onNodeWithContentDescription("Start slideshow").isDisplayed() }
            tapAt(CENTRE)
            waitFor("a centre tap hides the controls") { !controlsShown() }
            tapAt(CENTRE)
            waitFor("the gallery is still on its first page") { compose.onNodeWithContentDescription("Page 1 of $PAGES").isDisplayed() }
        }
    }

    @Test
    fun aSlideshowGivesEachTwoPageSpreadOneStay() {
        openGallery()
        showControlsInLandscape()
        activate(compose.onNodeWithContentDescription("Open media overview"))
        activate(compose.onNodeWithText("Two pages"))
        activate(compose.onNodeWithContentDescription("Close media overview"))
        waitFor("the first two pages are shown together") { pairShown() }
        activate(compose.onNodeWithContentDescription("Start slideshow"))
        val turns = listOf(3, 5, 7).map { page ->
            waitFor("the slideshow shows the spread that starts with page $page", timeoutMillis = SPREAD_WAIT_MS, clockStepMillis = CHANNEL_CLOCK_STEP_MS) {
                compose.onNodeWithContentDescription(", page $page", substring = true).isDisplayed()
            }
            System.nanoTime() / 1_000_000L
        }
        val stays = turns.zipWithNext { from, to -> to - from }
        Log.i(DEVICE_WAITS_TAG, "spread stays $stays ms")
        assertTrue("a spread stays about five seconds, not ten: $stays ms", stays.all { it in 4_500L..8_500L })
    }

    private fun showControlsInLandscape() {
        waitFor("the Viewer is open") { controlsShown() }
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitForIdle()
        if (!controlsShown()) tapAt(CENTRE)
        waitFor("the controls show") { controlsShown() }
    }

    private fun pairShown() = compose.onNodeWithText("1–2 / $PAGES", substring = true, useUnmergedTree = true).isDisplayed()

    private fun controlsShown() = compose.onNodeWithContentDescription("Back").isDisplayed()

    private fun tapAt(fraction: Float) {
        compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true).performTouchInput {
            click(Offset(width * fraction, height * 0.5f))
        }
        compose.mainClock.advanceTimeBy(TAP_SETTLE_MS)
        compose.waitForIdle()
    }

    private fun openGallery() {
        io {
            container.data.recentsRepository.recordSearch(
                Query(QueryMode.Source(SourceKey.PIXIV), listOf("multi"), emptyList(), SortMode.POPULAR, null),
                RECENT_SEARCH,
            )
        }
        launch()
        showGallery()
    }

    private fun showGallery() {
        library(LibrarySection.History)
        openRecentsSection("Searches")
        activate(compose.onNodeWithTag("Recent search:$RECENT_SEARCH"))
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV)[GALLERY].id))
        waitFor("gallery card is displayed") { card.isDisplayed() }
        activate(card)
    }

    private fun stripPageShown() = (1..PAGES).any { compose.onNodeWithContentDescription("Page $it").isDisplayed() }

    private companion object {
        const val GALLERY = 3
        const val PAGES = 8
        const val LEFT_EDGE = 0.08f
        const val CENTRE = 0.5f
        const val RIGHT_EDGE = 0.92f
        const val TAP_SETTLE_MS = 600L
        const val SPREAD_WAIT_MS = 30_000L
        const val RECENT_SEARCH = "journey:modes"
    }
}
