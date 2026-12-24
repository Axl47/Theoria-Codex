package com.theoriacodex.app.ui.routes

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.fixtures.showJourney
import com.theoriacodex.app.fixtures.tearDownJourney
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.library.librarySectionTag
import com.theoriacodex.app.media.mediaDurationKey
import com.theoriacodex.app.statistics.statisticsPostKey
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.TheoriaAppContent
import com.theoriacodex.app.ui.components.codexFeedFabContext
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.StoredMediaDurationKey
import com.theoriacodex.data.repository.StoredMediaDurationState
import com.theoriacodex.domain.model.ImageRef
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
class CodexTilePlayTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    private val codexId = profileScopedCodexId(DEFAULT_MAIN_PROFILE_ID, "shelf")
    private val posts = listOf("first", "second", "third").map { id ->
        val media = ImageRef(null, "/nonexistent/tile-$id.gif", "image/gif", isAnimated = true)
        testPost(SourceKey.PIXIV, id).copy(preview = media, full = media, media = listOf(media))
    }

    @Test fun `Play on a Codex tile starts from the oldest when that is the Codex's saved sort`() =
        assertPlays(CodexSortMode.OLDEST_SAVED, listOf("first", "second", "third"))

    @Test fun `Play on a Codex tile follows a saved sort by opens`() =
        assertPlays(CodexSortMode.MOST_OPENED, listOf("second", "third", "first")) {
            data.statisticsRepository.recordCodexPostOpen(DEFAULT_MAIN_PROFILE_ID, codexId, statisticsPostKey(posts[1].id), "second")
        }

    @Test fun `Play on a Codex tile follows a saved sort by length with the lengths stored before the app started`() =
        assertPlays(CodexSortMode.LONGEST, listOf("second", "first", "third")) {
            listOf(posts[0] to 2_000L, posts[1] to 3_000L, posts[2] to 1_000L).forEach { (post, durationMs) ->
                data.mediaDurationRepository.put(
                    StoredMediaDurationKey(post.id, mediaDurationKey(post).mediaFingerprint), StoredMediaDurationState.Known(durationMs, "ACTIVE_PLAYER"),
                )
            }
        }

    private fun assertPlays(sort: CodexSortMode, expected: List<String>, seed: suspend JourneyAppContainer.() -> Unit = {}) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retention = ViewerSessionRetentionViewModel()
        val graph = runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), mapOf(SourceKey.PIXIV to posts), scope).also { graph ->
                graph.awaitReady()
                graph.data.codexRepository.ensureCodex(codexId, "Shelf")
                posts.forEach { post ->
                    graph.data.codexRepository.addItems(codexId, listOf(post))
                    Thread.sleep(2)
                }
                graph.data.uiRestoreRepository.setFeedFabRestoreState(codexFeedFabContext(codexId), FeedFabRestoreState(sortMode = sort.name))
                graph.seed()
            }
        }
        var hideApp = {}
        try {
            hideApp = compose.showJourney { TheoriaAppContent(graph, retention, viewModel<AppShellViewModel>()) }
            compose.waitUntilSettled(15_000) { compose.onAllNodesWithContentDescription("Library").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Library").performClick()
            val codices = librarySectionTag(LibrarySection.Codices)
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithTag(codices).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(codices).performClick()
            val tile = hasText("Shelf") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)
            compose.waitUntilSettled(10_000) { compose.onAllNodes(tile).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(tile).performSemanticsAction(SemanticsActions.OnLongClick)
            compose.waitUntilSettled(10_000) { compose.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("Play").performSemanticsAction(SemanticsActions.OnClick)
            val deadline = System.nanoTime() + 10_000_000_000L
            while (retention.session.value == null && System.nanoTime() < deadline) compose.mainClock.advanceTimeByFrame()
            assertEquals(expected, retention.session.value?.posts?.map { post -> post.id.sourcePostId })
            compose.mainClock.autoAdvance = true
        } finally {
            compose.tearDownJourney(graph, scope, hideApp)
        }
    }
}
