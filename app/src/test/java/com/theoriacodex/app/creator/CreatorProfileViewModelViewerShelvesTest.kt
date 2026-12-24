package com.theoriacodex.app.creator

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.loadedPosts
import com.theoriacodex.app.testing.testPost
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
    fun `the Viewer opens and dismisses the creator feed's related shelf`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(seed) }
        val owner = CreatorProfileViewModel(engine, SavedStateHandle(), this, CreatorRelatedLoader { listOf(testPost(sourcePostId = "similar")) })
        owner.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()

        assertEquals(ViewerStreamSource.CREATOR_PROFILE, owner.streamSource)
        owner.related.show(seed)
        advanceUntilIdle()
        assertEquals(listOf("similar"), owner.state.value.relatedPosts.loadedPosts.map { it.id.sourcePostId })
        owner.related.retry()
        owner.related.clear()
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
