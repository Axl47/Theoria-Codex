package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.recommend.FOR_YOU_FILTERS_TAG
import com.theoriacodex.app.recommend.FOR_YOU_MIX_LANE_TAG_PREFIX
import com.theoriacodex.app.recommend.FOR_YOU_ORIGIN_TAG
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

class ForYouLaneControlsJourneyTest : AppJourneyFixture() {
    @Test
    fun showLessLastsUntilShowMoreAndLeavesTheLaneInTheMix() {
        openDeck()
        val lane = checkNotNull(origin())
        longPress(compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG))
        activate(compose.onNodeWithText("Show less of this"))
        waitFor("the dial is saved") { dials().showLess.isNotEmpty() }

        longPress(compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG))
        waitFor("the menu offers Show more") { compose.onAllNodesWithText("Show more of this").fetchSemanticsNodes().isNotEmpty() }
        activate(compose.onNodeWithText("Show more of this"))
        waitFor("the dial is cleared") { dials().showLess.isEmpty() }
        assertEquals(lane, origin())
    }

    @Test
    fun snoozeTakesTheLaneOffTheCardUntilFiltersWakesIt() {
        openDeck()
        val lane = checkNotNull(origin())
        longPress(compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG))
        waitFor("the menu offers Snooze for today") { compose.onAllNodesWithText("Snooze for today").fetchSemanticsNodes().isNotEmpty() }
        activate(compose.onNodeWithText("Snooze for today"))
        waitFor("the snooze is saved") { dials().snoozed.isNotEmpty() }
        waitFor("the card no longer names the snoozed lane") { origin() != lane }

        activate(compose.onNodeWithTag(FOR_YOU_FILTERS_TAG))
        waitFor("Filters lists the snoozed lane") { compose.onAllNodes(snoozed).fetchSemanticsNodes().isNotEmpty() }
        activate(compose.onNode(snoozed))
        waitFor("waking the lane forgets the snooze") { dials().snoozed.isEmpty() }
        waitFor("the lane is back in the Mix") {
            compose.onAllNodes(snoozed).fetchSemanticsNodes().isEmpty() && compose.onAllNodes(laneChip).fetchSemanticsNodes().any { it.text() == lane }
        }
    }

    private val snoozed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Snoozed")

    private val laneChip = SemanticsMatcher("a Mix lane") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(FOR_YOU_MIX_LANE_TAG_PREFIX) == true
    }

    private fun SemanticsNode.text(): String? = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }

    private fun openDeck() {
        launch()
        tab("For You")
        waitFor("deck origin is displayed", timeoutMillis = 15_000) { compose.onAllNodesWithTag(FOR_YOU_ORIGIN_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun dials() = io { container.data.forYouLaneDials.observe("profile-main").first() }

    private fun origin(): String? =
        compose.onAllNodesWithTag(FOR_YOU_ORIGIN_TAG).fetchSemanticsNodes().singleOrNull()?.text()
}
