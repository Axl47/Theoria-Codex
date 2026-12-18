package com.theoriacodex.app.journeys

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.search.LAST_ACTIVE_QUERY_KEY
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerTrailJourneyTest : AppJourneyFixture() {
    @Test
    fun theDockSavesInOneTapAndATagForkReturnsToTheOriginalPost() {
        val original = posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST]
        val codex = io { container.content.ensureCodex(profileScopedCodexId("profile-main", "trail"), "Trail collection") }
        openSearchPost(ORIGINAL_POST, RECENT_SEARCH)
        waitFor("Viewer shows post ${original.id.sourcePostId}") { selectedPost() == original.id.sourcePostId }

        val save = compose.onNodeWithTag("viewer-dock-save")
        waitFor("Viewer save button offers Save to Trail collection") { save.isDisplayed() && save.description() == "Save to Trail collection" }
        activate(save)
        waitFor("original post is saved to the Trail collection") { io { container.content.observeCodexItems(codex.codexId).first() }.any { it.postId == original.id } }
        waitFor("Viewer save button shows Saved to Trail collection", timeoutMillis = 5_000) { save.description()?.startsWith("Saved to Trail collection") == true }

        activate(compose.onNodeWithTag("viewer-trail-chip-tag:green"))
        val path = compose.onNodeWithTag("viewer-trail-path")
        waitFor("trail title is displayed", timeoutMillis = 15_000) { path.isDisplayed() }
        val forkStart = selectedPost()

        compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true).performTouchInput {
            swipe(start = Offset(width * 0.85f, height * 0.5f), end = Offset(width * 0.15f, height * 0.5f), durationMillis = 400L)
        }
        waitFor("Viewer moved to another post in the fork") { selectedPost().let { it != null && it != forkStart } }

        activate(compose.onNodeWithContentDescription("Back"))
        waitFor("Viewer is back on the original post without the trail title") { !path.isDisplayed() && selectedPost() == original.id.sourcePostId }
    }

    @Test
    fun aTagTrailSavesItsSearchAndOpensItInSearch() {
        openGreenTrail()
        val save = compose.onNodeWithTag("viewer-trail-save-search")
        activate(save)
        waitFor("the trail's search is saved") { io { container.data.savedSearches.observeSavedSearches().first() }.isNotEmpty() }
        waitFor("the save button reads Saved") { save.description() == "Saved" }
        val savedQuery = io { container.data.savedSearches.observeSavedSearches().first() }.single().search.query
        assertEquals(QueryMode.Source(SourceKey.PIXIV), savedQuery.mode)
        assertEquals(setOf("multi", "green"), savedQuery.includeTags.toSet())

        val before = selectedPost()
        val previous = io { container.data.queryRepository.observeAppliedQuery(LAST_ACTIVE_QUERY_KEY).first() }
        val requests = container.registry.requests.size
        activate(compose.onNodeWithTag("viewer-trail-open-search"))
        waitFor("Search applies the trail above the Viewer", timeoutMillis = 15_000) {
            compose.onNodeWithTag("Search bar").isDisplayed() &&
                container.registry.requests.drop(requests).any { it.query.includeTags.toSet() == savedQuery.includeTags.toSet() }
        }
        val result = posts.getValue(SourceKey.PIXIV)[1]
        activate(compose.onNodeWithTag(searchCardTestTag(result.id)))
        waitFor("the search result opens in a separate Viewer") { selectedPost() == result.id.sourcePostId }
        scenario.recreate()
        waitFor("recreation keeps the branch result") { selectedPost() == result.id.sourcePostId }
        pressSystemBack()
        waitFor("the trail search is still on the stack") { compose.onNodeWithTag("Search bar").isDisplayed() }
        activate(compose.onNodeWithContentDescription("Back"))
        waitFor("Back restores the same post and step") { pathEnd() == "green" && selectedPost() == before }
        assertEquals(previous, io { container.data.queryRepository.observeAppliedQuery(LAST_ACTIVE_QUERY_KEY).first() })
        pressSystemBack()
        waitFor("the original search Viewer still owns its feed") {
            selectedPost() == posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST].id.sourcePostId && pathEnd() == null
        }
        pressSystemBack()
        val rootOnly = posts.getValue(SourceKey.PIXIV).first()
        waitFor("Home still shows results outside the trail") { compose.onNodeWithTag(searchCardTestTag(rootOnly.id)).isDisplayed() }
    }

    private fun openGreenTrail() {
        openSearchPost(ORIGINAL_POST, RECENT_SEARCH)
        waitFor("Viewer shows the original post") { selectedPost() == posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST].id.sourcePostId }
        activate(compose.onNodeWithTag("viewer-trail-chip-tag:green"))
        waitFor("trail title is displayed", timeoutMillis = 15_000) { compose.onNodeWithTag("viewer-trail-path").isDisplayed() }
    }

    @Test
    fun creatorViewerEditsTheOpeningTrailSearchAndLeavesHomeAlone() {
        openGreenTrail()
        val home = io { container.data.queryRepository.observeAppliedQuery(LAST_ACTIVE_QUERY_KEY).first() }
        val trailPost = selectedPost()
        activate(compose.onNodeWithTag("viewer-trail-open-search"))
        val pixiv = posts.getValue(SourceKey.PIXIV)
        activate(compose.onNodeWithTag(searchCardTestTag(pixiv[1].id)))
        waitFor("the branch result opens") { selectedPost() == pixiv[1].id.sourcePostId }
        activate(compose.onNodeWithContentDescription("Info"))
        activate(compose.onNodeWithContentDescription("Open Journey artist's profile"))
        activate(compose.onNodeWithTag(searchCardTestTag(pixiv[0].id)))
        waitFor("the creator Viewer opens") { selectedPost() == pixiv[0].id.sourcePostId }
        holdInfoTag("landscape", "Include landscape in Search")
        val before = container.registry.requests.size
        activate(compose.onNodeWithText("Search"))
        waitFor("the edited search runs") {
            compose.onNodeWithTag("Search bar").isDisplayed() && container.registry.requests.drop(before).any { it.pageToken == null }
        }
        val applied = container.registry.requests.drop(before).first { it.pageToken == null }.query
        assertEquals(setOf("multi", "green", "landscape"), applied.includeTags.toSet())
        assertEquals(home, io { container.data.queryRepository.observeAppliedQuery(LAST_ACTIVE_QUERY_KEY).first() })
        pressSystemBack()
        waitFor("Back returns to the trail") { pathEnd() == "green" && selectedPost() == trailPost }
    }

    @Test
    fun anAddedTagBecomesAStepAndRemovingAnEarlierStepReRunsIt() {
        openSearchPost(ORIGINAL_POST, ADD_REMOVE_SEARCH, tags = listOf("landscape"))
        waitFor("Viewer shows the original post") { selectedPost() == posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST].id.sourcePostId }

        activate(compose.onNodeWithTag("viewer-trail-chip-tag:green"))
        waitFor("green step is on the path", timeoutMillis = 15_000) { pathEnd() == "green" }

        addTag("pixiv", "pixiv_seed")
        waitFor("pixiv seed step is on the path", timeoutMillis = 15_000) { pathEnd() == "pixiv seed" }
        addTag("mul", "multi")
        waitFor("multi step is on the path", timeoutMillis = 15_000) { pathEnd() == "multi" }

        activate(compose.onNodeWithTag("viewer-trail-path"))
        val green = compose.onNodeWithTag("viewer-trail-crumb-1")
        waitFor("green crumb is displayed") { green.isDisplayed() }
        green.performTouchInput { longClick() }
        activate(compose.onNodeWithText("Remove from trail"))
        waitFor("the path re-ran without green", timeoutMillis = 20_000) { pathText() == "pixiv seed › multi" }

        val rerun = container.registry.requests.last { it.pageToken == null }.query.includeTags
        assertEquals(setOf("multi", "pixiv_seed", "landscape"), rerun.toSet())
    }

    @Test
    fun holdingAnInfoSheetTagStartsAddsRemovesAndRestartsTheTrail() {
        openSearchPost(ORIGINAL_POST, INFO_SHEET_SEARCH, tags = listOf("landscape"))
        waitFor("Viewer shows the original post") { selectedPost() == posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST].id.sourcePostId }

        holdInfoTag("multi", "Start a trail")
        waitFor("multi starts the trail", timeoutMillis = 15_000) { pathEnd() == "multi" }
        holdInfoTag("pixiv_seed", "Add to trail")
        waitFor("pixiv seed is added", timeoutMillis = 15_000) { pathEnd() == "pixiv seed" }
        holdInfoTag("multi", "Remove from trail")
        waitFor("the trail re-ran without multi", timeoutMillis = 20_000) { pathText() == "landscape › pixiv seed" }
        holdInfoTag("multi", "Start a new trail")
        waitFor("a new trail starts from multi", timeoutMillis = 20_000) { pathText() == "landscape › multi" }
    }

    @Test
    fun aTagOnlyThisPostHasAddsNoStepAndSaysSo() {
        openSearchPost(ORIGINAL_POST, ONLY_HERE_SEARCH, tags = listOf("landscape"))
        waitFor("Viewer shows the original post") { selectedPost() == posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST].id.sourcePostId }

        addTag("only", ONLY_HERE_TAG)
        waitFor("the step says it has no other posts, on screen", timeoutMillis = 15_000) {
            compose.onAllNodes(hasText("No other posts")).fetchSemanticsNodes().isNotEmpty() && compose.onNode(hasText("No other posts")).isDisplayed()
        }
        assertEquals(null, pathEnd())
        assertEquals(posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST].id.sourcePostId, selectedPost())
    }

    @Test
    fun inLandscapeTheAddTagSheetShowsEverySuggestionAboveTheKeyboard() {
        openSearchPost(ORIGINAL_POST, LANDSCAPE_SEARCH, tags = listOf("landscape"))
        waitFor("Viewer shows the original post") { selectedPost() == posts.getValue(SourceKey.PIXIV)[ORIGINAL_POST].id.sourcePostId }
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        waitFor("the Viewer turns to landscape") {
            var shown = Configuration.ORIENTATION_UNDEFINED
            scenario.onActivity { shown = it.resources.configuration.orientation }
            shown == Configuration.ORIENTATION_LANDSCAPE
        }
        compose.onNodeWithTag("viewer-trail-row").performScrollToKey("add")
        activate(compose.onNodeWithContentDescription("Add tag"))
        compose.onNodeWithTag("trail-tag-field").performTextInput("a_long")
        waitFor("every matching tag is on screen at once") { ROW_FILLERS.all { compose.onNodeWithTag("trail-tag-suggestion-$it").isDisplayed() } }
    }

    override fun customizePost(index: Int, post: Post): Post =
        if (index == ORIGINAL_POST) post.copy(canonicalTags = post.canonicalTags + ONLY_HERE_TAG + ROW_FILLERS) else post

    private fun holdInfoTag(tag: String, action: String) {
        activate(compose.onNodeWithContentDescription("Info"))
        val sheetTag = hasText(tag) and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)
        waitFor("info sheet shows $tag") { compose.onAllNodes(sheetTag).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(sheetTag)[0].performTouchInput { longClick() }
        activate(compose.onNodeWithText(action))
    }

    private fun addTag(typed: String, tag: String) {
        compose.onNodeWithTag("viewer-trail-row").performScrollToKey("add")
        activate(compose.onNodeWithContentDescription("Add tag"))
        compose.onNodeWithTag("trail-tag-field").performTextInput(typed)
        activate(compose.onNodeWithTag("trail-tag-suggestion-$tag"))
    }

    private fun pathEnd() = pathText()?.substringAfterLast(" › ")

    private fun pathText(): String? = compose.onAllNodes(hasTestTag("viewer-trail-path")).fetchSemanticsNodes()
        .firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text

    private fun SemanticsNodeInteraction.description(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private companion object {
        const val ORIGINAL_POST = 3
        const val RECENT_SEARCH = "journey:trail"
        const val ADD_REMOVE_SEARCH = "journey:trail-edit"
        const val ONLY_HERE_SEARCH = "journey:trail-only"
        const val INFO_SHEET_SEARCH = "journey:trail-info"
        const val LANDSCAPE_SEARCH = "journey:trail-landscape"
        const val ONLY_HERE_TAG = "only_here"
        val ROW_FILLERS = listOf("a_long_fixture_tag_one", "a_long_fixture_tag_two", "a_long_fixture_tag_three")
    }
}
