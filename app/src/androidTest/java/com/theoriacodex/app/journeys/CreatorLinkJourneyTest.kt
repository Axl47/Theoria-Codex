package com.theoriacodex.app.journeys

import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CreatorLinkJourneyTest : AppJourneyFixture() {
    @Test
    fun linkingMergesTheFeedFollowsAsOneAndUnlinkingLeavesEveryFollowIntact() {
        val gelbooru = posts.getValue(SourceKey.GELBOORU).first().creatorProfile!!
        val pixiv = posts.getValue(SourceKey.PIXIV).first().creatorProfile!!
        io { CreatorFollowsRepository(container.data.settingsRepository).follow(gelbooru, emptyList()) }
        val before = settings().followedCreators.map { it.membershipId }
        openCreatorPage()

        activate(compose.onNodeWithContentDescription("More creator actions"))
        activate(compose.onNodeWithText("Linked profiles"))
        waitFor("the other profile is offered") { compose.onAllNodesWithText("Gelbooru").fetchSemanticsNodes().isNotEmpty() }
        activate(compose.onAllNodesWithText("Gelbooru").onFirst())
        waitFor("the profiles are linked") { settings().creatorAliases == listOf(listOf(pixiv, gelbooru)) }
        assertEquals(before, settings().followedCreators.map { it.membershipId })

        waitFor("one page names both sources") {
            compose.onNodeWithContentDescription("Pixiv, Gelbooru").isDisplayed()
        }
        activate(compose.onNodeWithContentDescription("Close linked profiles"))
        waitFor("the sheet is closed") { compose.onAllNodesWithText("Link another").fetchSemanticsNodes().isEmpty() }
        activate(compose.onNodeWithText("Follow"))
        waitFor("both profiles are followed") { settings().followedCreators.map { it.creator } == listOf(gelbooru, pixiv) }
        activate(compose.onNodeWithText("Following"))
        waitFor("neither profile is followed") { settings().followedCreators.isEmpty() }
        activate(compose.onNodeWithContentDescription("Unfollowed", substring = true))
        waitFor("both follows are back") { settings().followedCreators.size == 2 }

        activate(compose.onNodeWithContentDescription("More creator actions"))
        activate(compose.onNodeWithText("Linked profiles"))
        activate(compose.onAllNodesWithText("Unlink").onLast())
        waitFor("the profiles are unlinked") { settings().creatorAliases.isEmpty() }
        assertTrue(settings().followedCreators.size == 2)
    }

    private fun settings(): AppSettings = io { container.data.settingsRepository.observeSettings().first() }

    private fun openCreatorPage() {
        io {
            container.data.recentsRepository.recordSearch(
                Query(QueryMode.Source(SourceKey.PIXIV), listOf("multi"), emptyList(), SortMode.POPULAR, null, null),
                RECENT_SEARCH,
            )
        }
        launch()
        library(LibrarySection.History)
        openRecentsSection("Searches")
        activate(compose.onNodeWithTag("Recent search:$RECENT_SEARCH"))
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV).first().id))
        waitFor("creator search card is displayed") { card.isDisplayed() }
        longPress(card)
        activate(compose.onNodeWithContentDescription("Open Journey artist's profile"))
    }

    private companion object {
        const val RECENT_SEARCH = "journey:creator-link"
    }
}
