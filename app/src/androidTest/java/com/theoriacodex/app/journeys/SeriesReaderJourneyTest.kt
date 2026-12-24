package com.theoriacodex.app.journeys

import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.fixtures.series.FixtureSeries
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.SeriesEntry
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesReaderJourneyTest : SeriesJourneyFixture() {
    private var previousSink: DiagnosticSink? = null

    @After fun restoreChapters() {
        FixtureSeries.extraChapters = emptyList()
        FixtureSeries.opensFail = false
        previousSink?.let(Diagnostics::install)
    }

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
    fun theLastPageOfAChapterTurnsToATransitionPageThatNamesTheGap() {
        launch()
        openFixtureChapter(number = 2, group = "Group A", page = 2)
        waitFor("chapter 2 is where it was left") { position(2) == 2L }
        hideControls()

        tapAt(RIGHT_EDGE)
        waitFor("the tap turned to its last page") { position(2) == 3L }
        tapAt(RIGHT_EDGE)
        waitFor("the transition page names the gap") { compose.onNodeWithText("Missing chapter 3", useUnmergedTree = true).isDisplayed() }
        assertEquals("the transition page records nothing", 0L, position(4))

        compose.onNodeWithText("Finished").performTouchInput { click(Offset(width * RIGHT_EDGE, height * 0.5f)) }
        compose.waitForIdle()
        waitFor("the next turn opens chapter 4") { position(4) == 1L }
    }

    @Test
    fun aVolumeNumberedInFullWidthDigitsLeavesTheOtherChaptersReadable_adr_0312() {
        FixtureSeries.extraChapters = listOf(SeriesEntry("/fixture-saga/volume-3", "Vol.３ 第3話", 3f, "Group C"))
        launch()
        openFixtureChapter(number = 1)
        waitFor("chapter 1 opens on its first page") { position(1) == 1L }
    }

    @Test
    fun aChapterThatFailsToOpenSaysSoAndLeavesBackWorking_adr_0192() {
        FixtureSeries.opensFail = true
        val logged = CopyOnWriteArrayList<String>()
        previousSink = Diagnostics.install { area, message, _ -> logged += "$area: $message" }
        launch()
        openFixtureSeriesPage()
        val row = compose.onNode(hasText(FixtureSeries.chapter(5).name) and hasClickAction())
        waitFor("the series page lists chapter 5") { row.isDisplayed() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeAndWaitForEvent(
            {
                activate(row)
                waitFor("the failure is logged by its kind") {
                    "series: ${FixtureSeries.MANGA_SOURCE.id} chapter failed to open: IllegalStateException" in logged
                }
            },
            { event -> event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && "Couldn't open this chapter" in event.text.map { it.toString() } },
            MESSAGE_TIMEOUT_MS,
        )

        pressSystemBack()
        waitFor("Back returns to the Series tab") { compose.onNodeWithText(FixtureSeries.ANIME_TITLE).isDisplayed() }
        FixtureSeries.opensFail = false
        openFixtureChapter(number = 1)
        waitFor("the next chapter opened reads on") { position(1) == 1L }
    }

    @Test
    fun aOnePageChapterOffersTheOverview() {
        launch()
        openFixtureChapter(number = 5)
        hideControls()
        tapAt(CENTRE)
        waitFor("the controls show") { controlsShown() }
        waitFor("a one-page chapter offers the overview") { compose.onNodeWithContentDescription("Open media overview").isDisplayed() }
    }

    @Test
    fun twoPagesPickedInLandscapePairTheChapterAndCountTheSecondPage() {
        launch()
        openFixtureChapter(number = 1)
        showControlsInLandscape()
        activate(compose.onNodeWithContentDescription("Open media overview"))
        val spread = compose.onNodeWithText("Two pages")
        waitFor("landscape offers two pages") { spread.isDisplayed() }
        activate(spread)
        waitFor("the open overview shows the pick") { compose.onNode(hasText("Two pages") and isSelected()).isDisplayed() }
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("the second page of the pair counts as read") { position(1) == 2L }
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        openListedChapter(number = 1)
        showControlsInLandscape()
        waitFor("the reopened chapter is still paired") {
            compose.onNodeWithText("1–2 / 4", substring = true, useUnmergedTree = true).isDisplayed()
        }
        hideControls()

        tapAt(RIGHT_EDGE)
        waitFor("one turn reaches the last pair") { position(1) == 4L }
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    @Test
    fun aReaderRebuiltAfterPickingTwoPagesIsPairedFromItsFirstFrame() {
        launch()
        openFixtureChapter(number = 1)
        withTheScreenTurnedToLandscape {
            showControls()
            activate(compose.onNodeWithContentDescription("Open media overview"))
            val spread = compose.onNodeWithText("Two pages")
            waitFor("landscape offers two pages") { spread.isDisplayed() }
            activate(spread)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor("the pair shows") { pairShown() }

            compose.mainClock.autoAdvance = false
            try {
                scenario.recreate()
                compose.waitForIdle()
                assertTrue("the rebuilt reader's first frame is paired", pairShown())
            } finally {
                compose.mainClock.autoAdvance = true
            }
            waitFor("the rebuilt reader stays paired in landscape") { pairShown() && landscape() }
        }
    }

    private fun withTheScreenTurnedToLandscape(body: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        try {
            waitFor("the screen turns to landscape") { landscape() }
            body()
        } finally {
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }

    private fun landscape(): Boolean {
        var landscape = false
        scenario.onActivity { landscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        return landscape
    }

    private fun pairShown() = compose.onAllNodesWithText("1–2 / 4", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun showControlsInLandscape() {
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitForIdle()
        showControls()
    }

    private fun showControls() {
        if (!controlsShown()) tapAt(CENTRE)
        waitFor("the controls show") { controlsShown() }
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
        const val MESSAGE_TIMEOUT_MS = 10_000L
    }
}
