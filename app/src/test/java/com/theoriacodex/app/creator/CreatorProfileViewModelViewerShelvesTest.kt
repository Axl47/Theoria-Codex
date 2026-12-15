package com.theoriacodex.app.creator

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.loadedPosts
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.routes.ViewerRelatedShelves
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CreatorProfileViewModelViewerShelvesTest {
    @Test
    fun `the Viewer opens and dismisses the creator feed's related shelf, and ignores feeds without one`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(seed) }
        val owner = CreatorProfileViewModel(engine, SavedStateHandle(), this, CreatorRelatedLoader { listOf(testPost(sourcePostId = "similar")) })
        owner.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()
        val shelves = ViewerRelatedShelves { source -> owner.takeIf { it.streamSource == source } }

        listOf(ViewerStreamSource.SEARCH, ViewerStreamSource.FOR_YOU, ViewerStreamSource.CODEX).forEach { shelves.show(it, seed) }
        advanceUntilIdle()
        assertEquals(RelatedPostsUiState.Idle, owner.state.value.relatedPosts)
        shelves.show(ViewerStreamSource.CREATOR_PROFILE, seed)
        advanceUntilIdle()
        assertEquals(listOf("similar"), owner.state.value.relatedPosts.loadedPosts.map { it.id.sourcePostId })
        shelves.retry(ViewerStreamSource.CREATOR_PROFILE)
        shelves.dismiss(ViewerStreamSource.CREATOR_PROFILE)
        assertEquals(RelatedPostsUiState.Idle, owner.state.value.relatedPosts)
    }

    private fun creator(source: SourceKey, profileId: String): CreatorProfile {
        return CreatorProfile(
            source = source,
            displayName = "Creator $profileId",
            profileId = profileId,
            profileUrl = "https://example.test/$profileId",
            uploadsQuery = profileId,
        )
    }
}
