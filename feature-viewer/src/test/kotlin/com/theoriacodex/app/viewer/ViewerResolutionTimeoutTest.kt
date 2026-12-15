package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerResolutionState
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerResolutionTimeoutTest {
    private val sparse = post("sparse", SourceKey.HITOMI, emptyList())
    private val started = mutableListOf<PostId>()
    private val cancelled = mutableListOf<PostId>()
    private val silent = ViewerPostResolver { _, postId ->
        flow {
            started += postId
            try { awaitCancellation() } finally { cancelled += postId }
        }
    }

    @Test
    fun `a lookup that stays silent fails recoverably at the time limit and is cancelled`() = runTest {
        val owner = opened(silent)
        assertTimesOutAt(VIEWER_RESOLUTION_TIMEOUT_MS, owner)
        owner.clearSession()
    }

    @Test
    fun `an episode lookup has the longer series time limit`() = runTest {
        val owner = opened(silent, series = ViewerSeries.Watching())
        assertTimesOutAt(VIEWER_SERIES_RESOLUTION_TIMEOUT_MS, owner)
        owner.clearSession()
    }

    @Test
    fun `a post whose lookup timed out is looked up again once, when the user returns to it, and not when the feed grows`() = runTest {
        val owner = opened(silent)
        advance(VIEWER_RESOLUTION_TIMEOUT_MS)
        owner.onAction(ViewerAction.AppendPosts(requireNotNull(owner.state.value.session), listOf(post("later"))))
        owner.onAction(ViewerAction.SelectPage(1))
        runCurrent()
        assertEquals(listOf(sparse.id), started)

        owner.onAction(ViewerAction.SelectPage(0))
        advance(VIEWER_RESOLUTION_TIMEOUT_MS - 1)
        assertEquals(listOf(sparse.id, sparse.id), started)
        assertEquals(ViewerResolutionState(ViewerResolutionStatus.RESOLVING, attempt = 2), owner.resolution)
        owner.clearSession()
    }

    @Test
    fun `today a lookup that fails before offering the picked server applies the last server it offered and drops the failure`() = runTest {
        val offered = sparse.copy(media = listOf(ImageRef(url = null, localPath = null, mime = null, streams = listOf(MediaStream("https://a.example/v.m3u8", "A")))))
        val owner = opened(ViewerPostResolver { _, _ -> flow { emit(offered); throw IOException("server list failed") } }, series = ViewerSeries.Watching())
        owner.onAction(ViewerAction.ChooseStream("B"))
        runCurrent()

        val state = owner.state.value
        assertEquals(listOf("A"), state.currentMedia?.ref?.streams?.map { it.label })
        assertEquals(ViewerResolutionStatus.RESOLVED, owner.resolution.status)
        assertNull(owner.resolution.message)
        assertNull(state.mediaError)
        owner.clearSession()
    }

    private fun TestScope.opened(resolver: ViewerPostResolver, series: ViewerSeries? = null): ViewerViewModel =
        testViewerOwner(SavedStateHandle(), postResolver = resolver, scopeOverride = this).also { owner ->
            owner.replaceSession(session("timeout", listOf(sparse, post("loaded"))).copy(series = series))
        }

    private fun TestScope.assertTimesOutAt(limitMs: Long, owner: ViewerViewModel) {
        advance(limitMs - 1)
        assertEquals(ViewerResolutionState(ViewerResolutionStatus.RESOLVING, attempt = 1), owner.resolution)
        assertEquals(emptyList<PostId>(), cancelled)

        advance(1)
        assertEquals(
            ViewerResolutionState(ViewerResolutionStatus.FAILED, attempt = 1, message = "Post resolution timed out", recoverable = true),
            owner.resolution,
        )
        assertEquals(listOf(sparse.id), cancelled)
    }

    private fun TestScope.advance(byMs: Long) {
        advanceTimeBy(byMs)
        runCurrent()
    }

    private val ViewerViewModel.resolution: ViewerResolutionState get() = state.value.pages.first().resolution
}
