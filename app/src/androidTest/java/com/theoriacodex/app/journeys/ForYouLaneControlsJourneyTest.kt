package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.recommend.FOR_YOU_ORIGIN_TAG
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForYouLaneControlsJourneyTest : AppJourneyFixture() {
    @Test
    fun snoozingTheCardsLaneRemovesItWithoutHidingItsTag() {
        openDeck()
        val lane = checkNotNull(origin())
        longPress(compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG))
        activate(compose.onNodeWithText("Snooze for today"))

        waitFor("the deck moved past $lane", timeoutMillis = 15_000) { origin() != lane }
        assertNotEquals(lane, origin())
        assertTrue(dials().snoozedUntil.isNotEmpty())
        assertTrue(io { container.data.settingsRepository.observeSettings().first() }.forYouBlacklistByProfile.values.all { it.isEmpty() })
    }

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

    private fun openDeck() {
        launch()
        tab("For You")
        waitFor("deck origin is displayed", timeoutMillis = 15_000) { compose.onAllNodesWithTag(FOR_YOU_ORIGIN_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun dials() = io { container.data.forYouLaneDials.observe("profile-main").first() }

    private fun origin(): String? =
        compose.onAllNodesWithTag(FOR_YOU_ORIGIN_TAG).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }

    private fun currentCard(): String? {
        val card = SemanticsMatcher("a deck card") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("search_card_") == true
        }
        return compose.onAllNodes(card and hasAnyAncestor(hasTestTag("triage-deck"))).fetchSemanticsNodes()
            .singleOrNull()?.config?.get(SemanticsProperties.TestTag)
    }
}
