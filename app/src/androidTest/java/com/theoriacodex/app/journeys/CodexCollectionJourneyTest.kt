package com.theoriacodex.app.journeys

import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import com.theoriacodex.app.DEVICE_WAITS_TAG
import com.theoriacodex.app.library.LibrarySection
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.ui.components.codexFeedFabContext
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexCollectionJourneyTest : AppJourneyFixture() {
    override fun customizePost(index: Int, post: Post): Post {
        if (post.id.source != SourceKey.GELBOORU) return post
        val still = solidPoster("remote-$index", Color.HSVToColor(floatArrayOf(index * 40f % 360f, 0.6f, 0.9f)))
        return post.copy(preview = still, full = still, media = listOf(still))
    }

    @Test
    fun renameInPlaceAndBulkRemovalUndoReachDurableMemberships() {
        val collection = savedCollection()
        val original = io { container.content.observeCodexItems(collection.codexId).first() }
        val saved = posts.getValue(SourceKey.PIXIV).take(3)
        launch()
        library(LibrarySection.Codices)
        activate(compose.onNodeWithContentDescription("Library actions"))
        activate(compose.onNodeWithText("New Codex"))
        compose.onNodeWithText("Import").assertExists()
        compose.onNodeWithText("Name").performTextInput("Second collection")
        activate(compose.onNodeWithText("Save"))
        waitFor("repository holds a collection named Second collection") { io { container.content.observeCodices().first().any { it.name == "Second collection" } } }
        activate(compose.onNodeWithText("Journey collection"))

        activate(compose.onNodeWithText("Journey collection"))
        val name = compose.onNodeWithTag("codex-name-field")
        waitFor("collection name field is displayed") { name.isDisplayed() }
        name.performTextReplacement("Renamed collection")
        name.performImeAction()
        waitFor("collection is renamed to Renamed collection") { io { container.content.observeCodex(collection.codexId).first()?.name == "Renamed collection" } }
        waitFor("Renamed collection is listed") { compose.onAllNodesWithText("Renamed collection").fetchSemanticsNodes().isNotEmpty() }

        activate(compose.onNodeWithContentDescription("Select posts"))
        saved.take(2).forEach { post -> activate(compose.onNodeWithTag(searchCardTestTag(post.id))) }
        activate(compose.onNodeWithContentDescription("Remove 2 selected posts from this Codex"))
        waitFor("collection holds 1 post after removing 2") { io { container.content.observeCodexItems(collection.codexId).first().size == 1 } }
        assertEquals(listOf(saved.last().id), io { container.content.observeCodexItems(collection.codexId).first().map { it.postId } })
        activate(compose.onNodeWithText("Undo"))
        waitFor("collection holds 3 posts after Undo") { io { container.content.observeCodexItems(collection.codexId).first().size == 3 } }
        assertEquals(original, io { container.content.observeCodexItems(collection.codexId).first() })
    }

    @Test
    fun deletingFromDetailOffersUndoInTheLibraryTileItVacated() {
        val collection = savedCollection()
        val original = io { container.content.observeCodexItems(collection.codexId).first() }
        launch()
        library(LibrarySection.Codices)
        activate(compose.onNodeWithText("Journey collection"))
        activate(compose.onNodeWithContentDescription("More"))
        activate(compose.onNodeWithText("Delete Codex"))

        val offer = compose.onNodeWithText("Deleted Journey collection")
        waitFor("Deleted Journey collection offer is displayed") { offer.isDisplayed() }
        compose.onNodeWithContentDescription("Library actions").assertExists()
        assertEquals(original, io { container.content.observeCodexItems(collection.codexId).first() })
        activate(compose.onNodeWithText("Undo"))
        waitFor("Journey collection is listed again after Undo") { compose.onNodeWithText("Journey collection").isDisplayed() }
    }

    @Test
    fun playOnATileStartsWithTheFirstPostOfTheCodexsSavedSort() {
        val saved = collectionSortedOldestFirst(SourceKey.PIXIV)
        launch()
        library(LibrarySection.Codices)
        val tile = compose.onNodeWithText("Journey collection")
        waitFor("the Codex tile is displayed") { tile.isDisplayed() }
        tile.performTouchInput { longClick() }
        activate(compose.onNodeWithText("Play"))
        waitFor("the Viewer plays the posts oldest first", timeoutMillis = 60_000, clockStepMillis = CHANNEL_CLOCK_STEP_MS, diagnostics = ::watchTimes) {
            watchedPosts().size == saved.size
        }
        assertEquals(saved.map { it.id }, watchedPosts().map { it.post.id })
    }

    @Test
    fun playGivesItsFirstStillFiveSecondsWhenItsDetailsArriveAfterThePicture_adr_0259() {
        val saved = collectionSortedOldestFirst(SourceKey.GELBOORU)
        val details = CompletableDeferred<Unit>()
        container.registry.resolveGate = details
        launch()
        library(LibrarySection.Codices)
        activate(compose.onNodeWithText("Journey collection"))
        activate(compose.onNodeWithContentDescription("More"))
        activate(compose.onNodeWithText("Play"))
        waitFor("the first post is on screen and its details are asked for", clockStepMillis = CHANNEL_CLOCK_STEP_MS) {
            watchedPosts().map { it.post.id } == listOf(saved.first().id) && saved.first().id in container.registry.resolveRequests
        }
        val paintedBy = SystemClock.elapsedRealtime() + PAINT_MS
        waitFor("the first picture has had time to paint", clockStepMillis = CHANNEL_CLOCK_STEP_MS) { SystemClock.elapsedRealtime() >= paintedBy }
        details.complete(Unit)
        waitFor("the slideshow reaches the second post", timeoutMillis = 60_000, clockStepMillis = CHANNEL_CLOCK_STEP_MS, diagnostics = ::watchTimes) {
            watchedPosts().size == 2
        }
        val (first, second) = watchedPosts().map { it.viewedAtEpochMs }
        Log.i(DEVICE_WAITS_TAG, "the first still stayed ${second - first} ms")
        assertTrue("the first still leaves after five seconds, not the load limit (${second - first} ms)", second - first < FIRST_STAY_LIMIT_MS)
    }

    private fun collectionSortedOldestFirst(source: SourceKey): List<Post> {
        val collection = io { container.content.ensureCodex(profileScopedCodexId("profile-main", "journey"), "Journey collection") }
        val saved = posts.getValue(source).take(3)
        saved.forEach { post ->
            io { container.content.addItems(collection.codexId, listOf(post)) }
            Thread.sleep(5)
        }
        io {
            container.data.uiRestoreRepository.setFeedFabRestoreState(
                codexFeedFabContext(collection.codexId), FeedFabRestoreState(sortMode = CodexSortMode.OLDEST_SAVED.name),
            )
        }
        return saved
    }

    private fun savedCollection(): Codex = io {
        container.content.ensureCodex(profileScopedCodexId("profile-main", "journey"), "Journey collection")
            .also { container.content.addItems(it.codexId, posts.getValue(SourceKey.PIXIV).take(3)) }
    }

    private companion object {
        const val PAINT_MS = 2_000L
        const val FIRST_STAY_LIMIT_MS = 20_000L
    }
}
