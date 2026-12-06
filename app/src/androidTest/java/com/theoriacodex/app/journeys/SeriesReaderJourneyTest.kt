package com.theoriacodex.app.journeys

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.fixtures.series.FixtureSeries
import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesReaderJourneyTest : SeriesJourneyFixture() {
    @Test
    fun aTapOnTheRightEdgeTurnsAPageAndATapWithControlsShownOnlyHidesThem() {
        launch()
        openFixtureChapter(number = 1)
        waitFor("the first page is recorded") { position(1) == 1L }
        hideControls()

        tapAt(RIGHT_EDGE)
        waitFor("the tap turned to page 2") { position(1) == 2L }

        tapAt(CENTRE)
        waitFor("a centre tap shows the controls") { controlsShown() }
        tapAt(RIGHT_EDGE)
        waitFor("a tap with the controls shown hides them") { !controlsShown() }
        assertEquals("that tap did not turn the page", 2L, position(1))

        tapAt(RIGHT_EDGE)
        waitFor("with the controls hidden the next tap turns again") { position(1) == 3L }
    }

    @Test
    fun crossingIntoTheNextChapterNamesTheChapterMissingBetween() {
        launch()
        openFixtureChapter(number = 1, page = 3)
        hideControls()
        tapAt(RIGHT_EDGE)
        waitFor("the last page of chapter 1 shows") { position(1) == 4L }
        tapAt(RIGHT_EDGE)
        waitFor("chapter 2 opens on its first page") { position(2) == 1L }
        tapAt(RIGHT_EDGE)
        waitFor("chapter 2 turns to its second page") { position(2) == 2L }
        tapAt(RIGHT_EDGE)
        waitFor("the last page of chapter 2 shows") { position(2) == 3L }
        tapAt(RIGHT_EDGE)

        waitFor("the card names the missing chapter", timeoutMillis = 15_000) { compose.onNodeWithText("Missing chapter 3").isDisplayed() }
        assertEquals(1L, position(4))
    }

    @Test
    fun aOnePageChapterOffersTheOverviewAndTheEndOfTheSeriesSaysSo() {
        launch()
        openFixtureChapter(number = 5)
        hideControls()
        tapAt(CENTRE)
        waitFor("the controls show") { controlsShown() }
        waitFor("a one-page chapter offers the overview") { compose.onNodeWithContentDescription("Open media overview").isDisplayed() }
        tapAt(CENTRE)
        waitFor("the controls hide") { !controlsShown() }

        tapAt(RIGHT_EDGE)
        waitFor("the end of the series is named") { compose.onNodeWithText("No next chapter").isDisplayed() }
    }

    private fun position(number: Int): Long = io { checkNotNull(container.series).repository.entries(FixtureSeries.manga.id) }
        .filter { entry -> FixtureSeries.chapters.any { it.number == number && it.address == entry.entry.address } }
        .maxOf { it.position }

    private fun controlsShown() = compose.onNodeWithContentDescription("Back").isDisplayed()

    private fun hideControls() {
        if (controlsShown()) tapAt(CENTRE)
        waitFor("the controls hide") { !controlsShown() }
    }

    private fun tapAt(fraction: Float) {
        compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true).performTouchInput {
            click(Offset(width * fraction, height * 0.5f))
        }
        compose.waitForIdle()
    }

    private companion object {
        const val RIGHT_EDGE = 0.92f
        const val CENTRE = 0.5f
    }
}
