package com.theoriacodex.app.journeys

import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.fixtures.series.FixtureSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesTabJourneyTest : SeriesJourneyFixture() {

    @Test
    fun browsingSearchingAndOneSourcesResultsKeepTheirOwnListings() {
        launch()
        tab("Series")
        activate(compose.onNodeWithTag("series-view-browse"))
        awaitOnly(FixtureSeries.TITLE, without = FixtureSeries.ANIME_TITLE)
        activate(compose.onNodeWithTag("Series browsed source"))
        activate(compose.onNode(hasText("Fixture Anime") and hasClickAction()))
        awaitOnly(FixtureSeries.ANIME_TITLE, without = FixtureSeries.TITLE)

        compose.onNodeWithTag("Series search input").performTextInput("Fixture")
        compose.onNodeWithTag("Series search input").performImeAction()
        waitFor("both sources answer the search") {
            compose.onNodeWithText(FixtureSeries.TITLE).isDisplayed() && compose.onNodeWithText(FixtureSeries.ANIME_TITLE).isDisplayed()
        }

        val asked = FixtureSeries.searches.get()
        compose.onNode(hasText("Fixture Manga") and hasClickAction()).performTouchInput {
            click()
            advanceEventTime(DOUBLE_TAP_GAP_MS)
            click()
        }
        awaitOnly(FixtureSeries.TITLE, without = FixtureSeries.ANIME_TITLE)
        waitFor("the manga source opens on its own") { compose.onNodeWithTag("Dedicated source header").isDisplayed() }
        assertEquals("the source's results were handed over, not asked for again", asked, FixtureSeries.searches.get())
        waitForKeyboard(shown = false)

        pressSystemBack()
        waitFor("Back returns to both sources' results") {
            compose.onNodeWithText(FixtureSeries.TITLE).isDisplayed() && compose.onNodeWithText(FixtureSeries.ANIME_TITLE).isDisplayed()
        }
        pressSystemBack()
        awaitOnly(FixtureSeries.ANIME_TITLE, without = FixtureSeries.TITLE)
    }

    @Test
    fun aGenreOnASeriesPageOpensItsResultsAboveThePageAndBackReturnsThere() {
        launch()
        openFixtureSeriesPage()
        val about = compose.onNodeWithText("About this series")
        waitFor("the series page describes the series") { about.isDisplayed() }
        activate(about)
        val genre = compose.onNode(hasText("Fixture") and hasClickAction())
        waitFor("the expanded section offers the genre") { genre.isDisplayed() }
        val unscrolled = genre.getBoundsInRoot().top
        compose.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp(startY = centerY, endY = centerY - height / 8) }
        val left = genre.getBoundsInRoot().top
        assertTrue("the page scrolled", left < unscrolled)
        activate(genre)
        waitFor("the genre's results open") {
            compose.onNodeWithTag("Dedicated source header").isDisplayed() && compose.onNodeWithText(FixtureSeries.TITLE).isDisplayed()
        }

        pressSystemBack()
        waitFor("Back returns to the series page") {
            genre.isDisplayed() && compose.onAllNodesWithTag("Dedicated source header").fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()
        assertEquals(left, genre.getBoundsInRoot().top)
    }

    @Test
    fun aFollowedSeriesOpenedFromBrowseKeepsTheAuthorItsListingLeavesOut_adr_0015() {
        launch()
        val repository = checkNotNull(container.series).repository
        io { repository.store(FixtureSeries.manga.copy(author = "Fixture Author")) }
        tab("Series")
        activate(compose.onNodeWithTag("series-view-browse"))
        awaitOnly(FixtureSeries.TITLE, without = FixtureSeries.ANIME_TITLE)

        activate(compose.onNodeWithText(FixtureSeries.TITLE))

        waitFor("the page still names the author") { compose.onAllNodes(hasText("Fixture Author", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    private companion object {
        const val DOUBLE_TAP_GAP_MS = 80L
    }

    private fun awaitOnly(title: String, without: String) {
        waitFor("only $title shows") {
            compose.onNodeWithText(title).isDisplayed() && compose.onAllNodes(hasText(without)).fetchSemanticsNodes().isEmpty()
        }
    }
}
