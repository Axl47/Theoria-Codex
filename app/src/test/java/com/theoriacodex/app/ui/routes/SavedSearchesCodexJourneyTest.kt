package com.theoriacodex.app.ui.routes

import android.app.Application
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.recommend.FOR_YOU_FILTERS_TAG
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.ui.components.codexFeedFabContext
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.app.library.librarySectionTag
import com.theoriacodex.app.library.LibrarySection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.fixtures.showJourney
import com.theoriacodex.app.fixtures.tearDownJourney
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.TheoriaAppContent
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SavedSearchesCodexJourneyTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `Library opens merged saved searches and exclusion survives Viewer return and route reentry`() {
        val source = SourceKey.PIXIV
        val posts = savedSearchPosts(source)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), mapOf(source to posts), scope).also {
                it.awaitReady()
                listOf("a" to "First search", "b" to "Second search").forEach { (tag, name) ->
                    it.data.savedSearches.save(name, RecentSearchEntry(
                        Query(QueryMode.Source(source), listOf(tag), emptyList(), SortMode.NEWEST, null), tag, 1,
                    ))
                }
            }
        }
        var hideApp = {}
        try {
            hideApp = compose.showJourney { TheoriaAppContent(graph, viewModel<ViewerSessionRetentionViewModel>(), viewModel<AppShellViewModel>()) }
            openMergedSearches()
            val first = searchCardTestTag(posts[0].id)
            val second = searchCardTestTag(posts[1].id)
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(first).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(second).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, compose.onAllNodesWithTag(searchCardTestTag(posts[2].id)).fetchSemanticsNodes().size)
            compose.onNode(hasText("Searches") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
                .performTouchInput { longClick() }
            compose.onNodeWithContentDescription("Include First search").performClick()
            compose.onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(first).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag(second).fetchSemanticsNodes().isNotEmpty() }
            val verticalGrid = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            compose.onNode(verticalGrid, useUnmergedTree = true).performScrollToNode(hasTestTag(second))
            compose.onNodeWithTag(second).assertIsDisplayed().performClick()
            compose.waitUntilSettled(10_000) { compose.onNodeWithContentDescription("More actions").isDisplayed() }
            val roots = graph.registry.requests.count { it.pageToken == null }
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithContentDescription("More actions").fetchSemanticsNodes().isEmpty() }
            compose.waitUntilSettled(10_000) { compose.onNodeWithTag(second).isDisplayed() }
            compose.onNodeWithTag(second).assertIsDisplayed()
            assertEquals(roots, graph.registry.requests.count { it.pageToken == null })
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithText("Searches").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Searches").performScrollTo()
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(second).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(first).assertDoesNotExist()
            assertEquals(roots, graph.registry.requests.count { it.pageToken == null })
            verifySavedRouteReentry(graph, second, roots)
        } catch (failure: Throwable) {
            println(compose.onRoot().printToString())
            throw failure
        } finally {
            compose.tearDownJourney(graph, scope, hideApp)
        }
    }
    @Test fun `a post opened from a Saved shelf keeps that Codex's Animated only`() {
        val source = SourceKey.PIXIV
        val posts = savedSearchPosts(source).map { post ->
            val media = requireNotNull(post.full).copy(mime = "image/gif", isAnimated = true)
            if (post.id.sourcePostId == "first") post.copy(preview = media, full = media, media = listOf(media)) else post
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retention = ViewerSessionRetentionViewModel()
        val graph = runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), mapOf(source to posts), scope).also {
                it.awaitReady()
                it.data.savedSearches.save("First search", RecentSearchEntry(
                    Query(QueryMode.Source(source), listOf("a"), emptyList(), SortMode.NEWEST, null), "a", 1,
                ))
                it.data.uiRestoreRepository.setFeedFabRestoreState(
                    codexFeedFabContext(SAVED_SEARCHES_CODEX_ID), FeedFabRestoreState(animatedOnly = true),
                )
            }
        }
        var hideApp = {}
        try {
            hideApp = compose.showJourney { TheoriaAppContent(graph, retention, viewModel<AppShellViewModel>()) }
            openSavedShelves()
            val animated = searchCardTestTag(posts[0].id)
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(animated).fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.autoAdvance = false
            compose.onNodeWithTag(animated).performSemanticsAction(SemanticsActions.OnClick)
            val deadline = System.nanoTime() + 10_000_000_000L
            while (retention.session.value == null && System.nanoTime() < deadline) compose.mainClock.advanceTimeByFrame()
            assertEquals(SearchVisibilityFilters(animatedOnly = true), retention.session.value?.searchVisibilityFilters)
            compose.mainClock.autoAdvance = true
        } finally {
            compose.tearDownJourney(graph, scope, hideApp)
        }
    }

    @Test fun `a Saved shelf counts as new only the cards its Swipe new deck will show (ADR 0248)`() {
        val source = SourceKey.PIXIV
        val posts = savedSearchPosts(source).map { post -> if (post.id.sourcePostId == "first") post.copy(isVideo = true) else post }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), mapOf(source to posts), scope).also {
                it.awaitReady()
                val saved = it.data.savedSearches.save("First search", RecentSearchEntry(
                    Query(QueryMode.Source(source), listOf("a"), emptyList(), SortMode.NEWEST, null), "a", 1,
                ))
                val now = System.currentTimeMillis()
                val latest = listOf(posts[0].id, posts[2].id, PostId(source, "not-loaded")).map(PostId::markKey)
                it.data.uiRestoreRepository.updateSavedSearchNewPosts {
                    SavedSearchNewPosts(mapOf(saved.id to now), mapOf(saved.id to NewPostMarks(latestPostIds = latest, checkedAtEpochMs = 1)))
                }
                it.data.uiRestoreRepository.setFeedFabRestoreState(
                    codexFeedFabContext(SAVED_SEARCHES_CODEX_ID), FeedFabRestoreState(animatedOnly = true),
                )
            }
        }
        var hideApp = {}
        try {
            hideApp = compose.showJourney { TheoriaAppContent(graph, viewModel<ViewerSessionRetentionViewModel>(), viewModel<AppShellViewModel>()) }
            openSavedShelves()
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Swipe new posts in Searches").assertExists()
        } finally {
            compose.tearDownJourney(graph, scope, hideApp)
        }
    }

    @Test fun `a live Saved shelf's actions open a menu that manages it or starts a For You lane from its posts`() {
        val source = SourceKey.PIXIV
        val posts = savedSearchPosts(source)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), mapOf(source to posts), scope).also {
                it.awaitReady()
                it.data.savedSearches.save("First search", RecentSearchEntry(
                    Query(QueryMode.Source(source), listOf("a"), emptyList(), SortMode.NEWEST, null), "a", 1,
                ))
            }
        }
        var hideApp = {}
        try {
            hideApp = compose.showJourney { TheoriaAppContent(graph, viewModel<ViewerSessionRetentionViewModel>(), viewModel<AppShellViewModel>()) }
            openSavedShelves()
            compose.waitUntilSettled(10_000) {
                compose.onAllNodesWithTag(searchCardTestTag(posts[0].id)).fetchSemanticsNodes().isNotEmpty()
            }

            compose.onNodeWithContentDescription("Actions for Searches").performClick()
            compose.onNodeWithText("Manage").performClick()
            compose.onNodeWithContentDescription("Include First search").assertIsDisplayed()
            compose.onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick)

            compose.onNodeWithContentDescription("Actions for Searches").performClick()
            compose.onNodeWithText("More like this").performClick()
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(FOR_YOU_FILTERS_TAG).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            compose.tearDownJourney(graph, scope, hideApp)
        }
    }

    private fun openMergedSearches(): Unit {
        openSavedShelves()
        compose.onNodeWithText("Searches").performClick()
    }

    private fun openSavedShelves(): Unit {
        compose.waitUntilSettled(15_000) { compose.onAllNodesWithContentDescription("Library").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Library").performClick()
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(librarySectionTag(LibrarySection.Saved)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(librarySectionTag(LibrarySection.Saved)).performClick()
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithText("Searches").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Searches").performScrollTo()
    }

    private fun verifySavedRouteReentry(graph: JourneyAppContainer, second: String, roots: Int): Unit {
        compose.onRoot().performTouchInput { swipeDown(startY = centerY, endY = centerY + 300f) }
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(librarySectionTag(LibrarySection.Codices)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(librarySectionTag(LibrarySection.Codices)).performClick()
        compose.onNodeWithTag(librarySectionTag(LibrarySection.Saved)).performClick()
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithText("Searches").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Searches").performScrollTo()
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(second).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(roots, graph.registry.requests.count { it.pageToken == null })
        compose.onNodeWithTag(second).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntilSettled(10_000) { compose.onNodeWithContentDescription("More actions").isDisplayed() }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(librarySectionTag(LibrarySection.Saved)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithText("Searches").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Searches").performScrollTo().performClick()
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(second).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Searches") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Include First search").assertIsOff()
        compose.onNodeWithText("Exclude all").performClick()
        compose.onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(second).fetchSemanticsNodes().isEmpty() }
    }

    private fun savedSearchPosts(source: SourceKey): List<com.theoriacodex.domain.model.Post> {
        return listOf("first", "second", "shared").map { id ->
            val media = ImageRef(null, "/nonexistent/saved-$id.jpg", "image/jpeg")
            testPost(source, id).copy(preview = media, full = media, media = listOf(media), width = 160, height = 120,
                canonicalTags = if (id == "shared") listOf("a", "b") else listOf(if (id == "first") "a" else "b"))
        }
    }
}
