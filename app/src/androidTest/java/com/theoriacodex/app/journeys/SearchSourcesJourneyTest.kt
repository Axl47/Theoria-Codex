package com.theoriacodex.app.journeys

import androidx.compose.ui.test.isDisplayed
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
        container.registry.failingSource = SourceKey.GELBOORU
        activate(compose.onNodeWithContentDescription("Search source: Pixiv"))
        activate(compose.onNodeWithText("Select several"))
        activate(compose.onNodeWithContentDescription("Gelbooru"))
        activate(compose.onNodeWithText("Use 2 sources"))
        val partial = compose.onNodeWithContentDescription("Search source: Unified, 2 sources, 1 of 2 succeeded")
        waitFor("the grid is visible and marked partial") { partial.isDisplayed() && original.isDisplayed() }
        val before = container.registry.requests.size
        activate(partial)
        container.registry.failingSource = null
        activate(compose.onNodeWithContentDescription("Retry: Gelbooru"))
        waitFor("both sites have answered") {
            container.registry.requests.size > before &&
                compose.onNodeWithContentDescription("Search source: Unified, 2 sources").isDisplayed() && original.isDisplayed()
        }
        check(container.registry.requests.drop(before).filter { it.pageToken == null }.map { it.source } == listOf(SourceKey.GELBOORU))
    }
}
