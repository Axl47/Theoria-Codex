package com.theoriacodex.app.journeys

import android.app.UiAutomation
import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.fixtures.series.FixtureSeries
import com.theoriacodex.domain.series.SeriesEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesDownloadQueueJourneyTest : SeriesJourneyFixture() {
    private val downloads get() = checkNotNull(container.series).downloads
    private val fixtures = FixtureSeries.chapters
    private val unlisted = (101..140).map { SeriesEntry("/fixture-saga/unlisted-$it", "Chapter $it", it.toFloat()) }

    @Test
    fun theRingOpensALongQueueThatSurvivesRotationAndDownloadsFinishingWhileItIsOpen() {
        launch()
        tab("Series")
        val gear = compose.onNodeWithContentDescription("Settings")
        waitFor("the Series tab shows") { gear.isDisplayed() }
        val gearAlone = gear.getBoundsInRoot()
        assertEquals("nothing is queued yet", null, ring())
        io {
            checkNotNull(container.series).repository.store(FixtureSeries.manga, fixtures.map { it.entry } + unlisted)
            downloads.delete(FixtureSeries.manga.id, fixtures.mapTo(HashSet()) { it.address })
            downloads.download(FixtureSeries.anime.id, listOf(FixtureSeries.episode.address), automatic = true)
            downloads.download(FixtureSeries.manga.id, fixtures.map { it.address } + unlisted.map { it.address })
        }
        waitFor("the ring counts both lanes") { ring() == "0 of 46 done" }
        assertEquals("the gear stays where it was", gearAlone, gear.getBoundsInRoot())

        activate(compose.onNodeWithContentDescription("Downloads"))
        waitFor("the sheet lists the queue") { compose.onNodeWithText("Cancel all").isDisplayed() }
        sheetList().performScrollToNode(hasText(FixtureSeries.EPISODE_NAME))
        waitFor("the automatic download comes last") { compose.onNodeWithText(FixtureSeries.EPISODE_NAME).isDisplayed() }
        val firstRow = checkNotNull(firstRow())
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        try {
            automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
            waitFor("the screen turns to landscape") { orientation() == Configuration.ORIENTATION_LANDSCAPE }
            waitFor("the sheet keeps its place in landscape") { firstRow() == firstRow }
        } finally {
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
        waitFor("the screen turns back") { orientation() == Configuration.ORIENTATION_PORTRAIT }
        scenario.recreate()
        waitFor("the rebuilt screen keeps the sheet and its place") {
            compose.onNodeWithText("Cancel all").isDisplayed() && firstRow() == firstRow
        }

        sheetList().performScrollToNode(hasText("Chapter 5"))
        io { downloads.drain(automatic = false) }
        waitFor("finished chapters leave the open sheet") {
            compose.onAllNodesWithContentDescription("Cancel Chapter 5").fetchSemanticsNodes().isEmpty() && ring() == "5 of 46 done"
        }
        sheetList().performScrollToNode(hasText("Chapter 101"))
        waitFor("the held one waits behind the others and says why") {
            compose.onNodeWithText("Chapter 101").isDisplayed() && compose.onNodeWithText("Retrying").isDisplayed()
        }

        activate(compose.onNodeWithContentDescription("Cancel Chapter 101"))
        waitFor("a cancelled chapter leaves the count") { ring() == "5 of 45 done" }
        activate(compose.onNodeWithText("Cancel all"))
        waitFor("the sheet closes with the ring") { ring() == null && compose.onAllNodes(hasText("Cancel all")).fetchSemanticsNodes().isEmpty() }
        assertEquals(gearAlone, gear.getBoundsInRoot())
    }

    private fun ring(): String? = compose.onAllNodesWithContentDescription("Downloads").fetchSemanticsNodes()
        .firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.StateDescription) }

    private fun sheetList() = compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog()))

    private fun firstRow(): String? = compose.onAllNodesWithContentDescription("Cancel Chapter", substring = true).fetchSemanticsNodes()
        .filterNot { it.boundsInRoot.isEmpty }
        .minByOrNull { it.positionInRoot.y }
        ?.config?.getOrNull(SemanticsProperties.ContentDescription)?.single()

    private fun orientation(): Int {
        var shown = Configuration.ORIENTATION_UNDEFINED
        scenario.onActivity { shown = it.resources.configuration.orientation }
        return shown
    }
}
