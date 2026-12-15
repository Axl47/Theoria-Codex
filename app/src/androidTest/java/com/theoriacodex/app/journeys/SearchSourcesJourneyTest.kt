package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.SourceKey
import org.junit.Test

class SearchSourcesJourneyTest : AppJourneyFixture() {
    @Test
    fun choosingSeveralSourcesShowsPartialResultsAndRetriesOnlyTheFailure() {
        openRecentSearch("journey:sources")
        val original = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV).first().id))
        waitFor("the first grid opens") { original.isDisplayed() }
        container.registry.failingSources = setOf(SourceKey.GELBOORU)
        activate(compose.onNodeWithContentDescription("Search source: Pixiv"))
        activate(compose.onNodeWithText("Select several"))
        activate(compose.onNode(hasContentDescription("Gelbooru") and isToggleable()))
        activate(compose.onNodeWithText("Use 2 sources"))
        val partial = compose.onNodeWithContentDescription("Search source: Unified, 2 sources, 1 of 2 succeeded")
        waitFor("the grid is visible and marked partial") { partial.isDisplayed() && original.isDisplayed() }
        val before = container.registry.requests.size
        activate(partial)
        container.registry.failingSources = emptySet()
        activate(compose.onNodeWithContentDescription("Retry: Gelbooru"))
        waitFor("both sites have answered") {
            container.registry.requests.size > before &&
                compose.onNodeWithContentDescription("Search source: Unified, 2 sources").isDisplayed() && original.isDisplayed()
        }
        val retried = container.registry.requests.drop(before).single { it.pageToken == null }
        check(retried.source == SourceKey.GELBOORU)

        val afterRetry = container.registry.requests.size
        activate(compose.onNodeWithContentDescription("Search source: Unified, 2 sources"))
        activate(compose.onNodeWithText("Select several"))
        activate(compose.onNode(hasContentDescription("Pixiv") and isToggleable()))
        activate(compose.onNodeWithText("Use 1 source"))
        waitFor("narrowing to Gelbooru keeps the same tags and sort") {
            compose.onNodeWithContentDescription("Search source: Gelbooru").isDisplayed() &&
                container.registry.requests.drop(afterRetry).any {
                    it.source == SourceKey.GELBOORU && it.pageToken == null &&
                        it.query.includeTags == listOf("multi") && it.query.sort == retried.query.sort
                }
        }
    }
}
