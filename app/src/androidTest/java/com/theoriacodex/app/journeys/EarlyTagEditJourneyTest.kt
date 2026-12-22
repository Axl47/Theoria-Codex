package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.recommend.FOR_YOU_VIEW_OPTIONS_TAG
import com.theoriacodex.app.recommend.FOR_YOU_VIEW_TOGGLE_TAG
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.SourceKey
import org.junit.Test

class EarlyTagEditJourneyTest : AppJourneyFixture() {
    @Test
    fun aTagPickedInForYouAfterAColdStartLightsUpAndJoinsTheLastSearch_adr_0139() {
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV).first().id))
        openRecentSearch("journey:early")
        waitFor("the search shows its first post") { card.isDisplayed() }
        tab("For You")
        coldGraphRelaunch()
        activate(compose.onNodeWithTag(FOR_YOU_VIEW_OPTIONS_TAG))
        activate(compose.onNodeWithTag(FOR_YOU_VIEW_TOGGLE_TAG))

        longPress(card)
        activate(compose.onNodeWithText("Search terms"))
        activate(compose.onNode(hasText("blue") and isNotSelected()))
        waitFor("the tag reads Required") {
            compose.onNode(hasText("blue") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Required")).isDisplayed()
        }
        activate(compose.onNode(hasText("Search") and hasClickAction()))
        waitFor("the last search runs with the tag added") {
            container.registry.requests.any { it.query.includeTags == listOf("multi", "blue") }
        }
        waitFor("Search shows the result") { card.isDisplayed() }
    }
}
