package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

class SmartCodexJourneyTest : AppJourneyFixture() {
    private val pixiv get() = posts.getValue(SourceKey.PIXIV)

    @Test
    fun smartCodexSavedFromLibrarySearchFollowsRuleEditsAndLikesAndOpensInTheViewerWithoutRemove() {
        io {
            container.content.ensureCodex(profileScopedCodexId(DEFAULT_MAIN_PROFILE_ID, "hand"), "Hand")
                .also { container.content.addItems(it.codexId, pixiv.take(6)) }
        }
        launch()
        library(LibrarySection.Codices)
        activate(compose.onNodeWithContentDescription("Search Library"))
        val tagField = compose.onNodeWithText("Filter tags")
        waitFor("Library search opens on the Tags sheet") { tagField.isDisplayed() }
        tagField.performTextInput("blue")
        activate(compose.onAllNodes(hasText("blue", substring = false) and hasClickAction() and !hasSetTextAction())[0])
        pressSystemBack()

        activate(compose.onNodeWithText("Smart Codex", substring = false))
        activate(compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())))
        val smartId = smartCodexId()
        waitFor("the new Smart Codex shows its three blue posts") { compose.onNodeWithText("3 posts").isDisplayed() }

        activate(compose.onNodeWithContentDescription("Clear tags"))
        waitFor("clearing the rule's tag widens it to the whole Library") { compose.onNodeWithText("6 posts").isDisplayed() }
        activate(compose.onNodeWithText("Undo"))
        waitFor("Undo puts the rule's tag back") { compose.onNodeWithText("3 posts").isDisplayed() }

        activate(compose.onNodeWithContentDescription("Clear tags"))
        waitFor("the tag can be cleared again") { compose.onNodeWithText("6 posts").isDisplayed() }
        waitFor("the cleared tag is written to the stored rule") {
            storedRule(smartId)?.tags?.isEmpty() == true
        }

        activate(compose.onNodeWithContentDescription("Filter and sort"))
        activate(compose.onNodeWithText("Animated only"))
        waitFor("the filter joins the stored rule") { storedRule(smartId)?.animatedOnly == true }
        activate(compose.onNodeWithText("Reset"))
        waitFor("Reset empties the stored filter") { storedRule(smartId)?.animatedOnly == false }
        activate(compose.onNode(hasText("Undo") and hasAnyAncestor(hasTestTag("codex-filter-scroll"))))
        waitFor("Undo puts the filter back") { storedRule(smartId)?.animatedOnly == true }
        activate(compose.onNodeWithText("Reset"))
        waitFor("the filter can be reset again") { storedRule(smartId)?.animatedOnly == false }
        pressSystemBack()

        io { container.content.addItems(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), listOf(pixiv[10])) }
        waitFor("a like joins the Smart Codex without a network") { compose.onNodeWithText("7 posts").isDisplayed() }

        pressSystemBack()
        pressSystemBack()
        library(LibrarySection.Codices)
        val tile = compose.onNode(hasText("blue", substring = false) and hasText("7", substring = false))
        waitFor("the Smart tile shows its count") { tile.isDisplayed() }
        waitFor("the Smart tile is marked") { compose.onNodeWithContentDescription("Smart Codex").isDisplayed() }
        tab("Search")
        library(LibrarySection.Codices)
        waitFor("a re-opened grid shows the last-known count at once", timeoutMillis = 1_000) { tile.isDisplayed() }

        activate(tile)
        activate(compose.onNodeWithTag(searchCardTestTag(pixiv[10].id)))
        waitFor("the Viewer opens on the liked post") {
            io { container.data.recentsRepository.observeWatchedPosts().first().any { it.post.id == pixiv[10].id } }
        }
        activate(compose.onNodeWithContentDescription("Info", substring = true))
        activate(compose.onNodeWithContentDescription("More post actions"))
        waitFor("the post menu opens") { compose.onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithText("Remove from Codex").fetchSemanticsNodes().size)
    }

    @Test
    fun aConditionOnlyTheRuleHoldsCanBeUndoneAfterOneTapRemovesIt() {
        val before = SmartCodexRule(tags = listOf("gone"), source = SourceKey.DANBOORU, lookAlike = pixiv[0].id)
        val smartId = io {
            container.content.ensureCodex(profileScopedCodexId(DEFAULT_MAIN_PROFILE_ID, "hand"), "Hand")
                .also { container.content.addItems(it.codexId, pixiv.take(6)) }
            container.data.codexRepository.createSmartCodex(DEFAULT_MAIN_PROFILE_ID, "Similar", before).codexId
        }
        launch()
        library(LibrarySection.Codices)
        activate(compose.onNodeWithText("Similar"))

        activate(compose.onNodeWithText("Look-alikes"))
        waitFor("the chip drops the picture from the stored rule") { storedRule(smartId) == before.copy(lookAlike = null) }
        activate(compose.onNodeWithText("Undo"))
        waitFor("Undo puts the picture back") { storedRule(smartId) == before }

        activate(compose.onNodeWithText("gone"))
        val row = compose.onNode(hasText("gone") and hasText("0"))
        waitFor("the tag sheet lists the rule's tag") { row.isDisplayed() }
        activate(row)
        waitFor("the tag leaves the stored rule") { storedRule(smartId) == before.copy(tags = emptyList()) }
        activate(compose.onAllNodesWithText("Undo")[1])
        waitFor("Undo in the sheet puts the tag back") { storedRule(smartId) == before }
        waitFor("the tag is listed again") { row.isDisplayed() }
        pressSystemBack()

        activate(compose.onNodeWithContentDescription("Filter and sort"))
        activate(compose.onNode(hasText("All") and hasAnyAncestor(hasTestTag("codex-filter-scroll"))))
        waitFor("the source leaves the stored rule") { storedRule(smartId) == before.copy(source = null) }
        activate(compose.onNode(hasText("Undo") and hasAnyAncestor(hasTestTag("codex-filter-scroll"))))
        waitFor("Undo puts the source back") { storedRule(smartId) == before }
    }

    @Test
    fun aBooruCreatorIsListedOnceInTheTagFilter() {
        val drawn = pixiv.take(2).map { post ->
            post.copy(
                id = PostId(SourceKey.DANBOORU, post.id.sourcePostId),
                canonicalTags = listOf("carol_fixture"), rawTags = listOf("carol_fixture"), taxonomy = listOf(PostTaxonomyTerm("carol_fixture")),
                creatorProfiles = listOf(CreatorProfile(SourceKey.DANBOORU, "carol fixture", "carol_fixture", uploadsQuery = "carol_fixture")),
            )
        }
        io {
            container.content.ensureCodex(profileScopedCodexId(DEFAULT_MAIN_PROFILE_ID, "hand"), "Hand")
                .also { container.content.addItems(it.codexId, drawn + pixiv[2]) }
        }
        launch()
        library(LibrarySection.Codices)
        activate(compose.onNodeWithContentDescription("Search Library"))
        waitFor("the artist tag is listed") { compose.onAllNodes(hasText("carol_fixture") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithText("carol fixture").fetchSemanticsNodes().size)
    }

    private fun storedRule(id: String): SmartCodexRule? =
        (io { container.content.observeCodex(id).first() }?.smartRule as? SmartRule.Readable)?.rule

    private fun smartCodexId(): String {
        var id: String? = null
        waitFor("the Smart Codex is stored") {
            id = io { container.content.observeCodices().first() }.map { it.codexId }.firstOrNull(ProfileLibraryIds::isSmartCodex)
            id != null
        }
        return checkNotNull(id)
    }
}
