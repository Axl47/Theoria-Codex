package com.theoriacodex.app.journeys

import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

class PostMenuJourneyTest : AppJourneyFixture() {
    @Test
    fun searchCreatorProfileAndSavedHoldMenusOfferTheSameRows() {
        val post = posts.getValue(SourceKey.PIXIV).first()
        val card = compose.onNodeWithTag(searchCardTestTag(post.id))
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
        waitFor("search card is displayed") { card.isDisplayed() }

        longPress(card)
        assertSharedRows("Like")
        activate(compose.onAllNodesWithText("Like").onFirst())
        waitFor("the post is liked") {
            io { container.data.likesRepository.observeLikedPostIds("profile-main").first() } == setOf(post.id)
        }
        longPress(card)
        assertSharedRows("Liked")

        activate(compose.onNodeWithContentDescription(CREATOR_LINK))
        waitFor("creator page shows the post") { card.isDisplayed() }
        waitFor("the creator page itself shows no creator link") { !hasCreatorLink() }
        longPress(card)
        assertSharedRows("Liked", linksCreator = false)
        back()
        back()

        library(LibrarySection.Saved)
        waitFor("Saved shows the liked post") { card.isDisplayed() }
        longPress(card)
        assertSharedRows("Liked", alsoInOverflow = listOf("Go to Search"))
        back()
        assertEquals(setOf(post.id), io { container.data.likesRepository.observeLikedPostIds("profile-main").first() })
    }

    private fun assertSharedRows(like: String, linksCreator: Boolean = true, alsoInOverflow: List<String> = emptyList()) {
        listOf(like, "Save to Codex", "Download").forEach { label ->
            waitFor("the hold menu offers $label") { hasText(label) }
        }
        activate(compose.onNodeWithContentDescription("More post actions"))
        (listOf("Copy tags") + alsoInOverflow).forEach { label ->
            waitFor("the overflow menu offers $label") { hasText(label) }
        }
        back()
        waitFor("the hold menu ${if (linksCreator) "links" else "leaves out"} the creator") { hasCreatorLink() == linksCreator }
    }

    private fun hasCreatorLink() = compose.onAllNodesWithContentDescription(CREATOR_LINK).fetchSemanticsNodes().isNotEmpty()

    private fun hasText(label: String) = compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()

    private fun back() {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.waitForIdle()
    }

    private companion object {
        const val RECENT_SEARCH = "journey:post-menu"
        const val CREATOR_LINK = "Open Journey artist's profile"
    }
}
