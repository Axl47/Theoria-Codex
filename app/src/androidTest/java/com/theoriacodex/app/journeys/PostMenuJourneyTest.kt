package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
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
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

class PostMenuJourneyTest : AppJourneyFixture() {
    @Test
    fun searchCreatorProfileAndSavedHoldMenusOfferTheSameRowsAndAgreeWithTheHeartsAndTheViewer() {
        val post = posts.getValue(SourceKey.PIXIV).first()
        val card = compose.onNodeWithTag(searchCardTestTag(post.id))
        io {
            container.data.recentsRepository.recordSearch(
                Query(QueryMode.Source(SourceKey.PIXIV), listOf("multi"), emptyList(), SortMode.POPULAR, null),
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
        waitFor("the post is liked") { liked() == setOf(post.id) }
        waitFor("the Search heart reads the menu's like") { heartReads(post.id, "Liked") }
        activate(compose.onNode(heart(post.id), useUnmergedTree = true))
        waitFor("the heart unliked it") { liked().isEmpty() }
        longPress(card)
        assertSharedRows("Like")
        activate(compose.onAllNodesWithText("Like").onFirst())
        waitFor("the post is liked again") { liked() == setOf(post.id) }
        activate(card)
        waitFor("the Viewer heart reads the like") { viewerHeart("Unlike post").isDisplayed() }
        activate(viewerHeart("Unlike post"))
        waitFor("the Viewer heart unliked it") { liked().isEmpty() && viewerHeart("Like post").isDisplayed() }
        activate(viewerHeart("Like post"))
        waitFor("the Viewer heart liked it again") { liked() == setOf(post.id) && viewerHeart("Unlike post").isDisplayed() }
        back()
        waitFor("the Search heart reads the Viewer's like") { heartReads(post.id, "Liked") }
        longPress(card)
        assertSharedRows("Liked")

        activate(compose.onNodeWithContentDescription(CREATOR_LINK))
        waitFor("creator page shows the post") { card.isDisplayed() }
        waitFor("the creator page's heart reads the like") { heartReads(post.id, "Liked") }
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
        assertEquals(setOf(post.id), liked())
    }

    private fun liked() = io { container.data.likesRepository.observeLikedPostIds("profile-main").first() }

    private fun heart(id: PostId) = hasContentDescription("Like post") and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState) and hasAnyAncestor(hasTestTag(searchCardTestTag(id)))

    private fun heartReads(id: PostId, state: String) = compose.onAllNodes(
        heart(id) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state), useUnmergedTree = true,
    ).fetchSemanticsNodes().isNotEmpty()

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

    private fun viewerHeart(label: String) =
        compose.onNode(hasContentDescription(label) and hasClickAction() and hasAnyAncestor(hasTestTag("viewer-dock")))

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
