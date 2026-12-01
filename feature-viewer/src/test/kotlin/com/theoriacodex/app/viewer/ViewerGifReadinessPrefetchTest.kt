package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.gif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.image
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.queue
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerGifReadinessPrefetchTest {
    @Test
    fun `dropping current GIF readiness pauses an already-running neighbour GIF prefetch while firstMediaShown stays latched (ADR 0238)`() =
        runTest {
            val chunkOneDone = CompletableDeferred<Unit>()
            val allowChunkTwoCheck = CompletableDeferred<Unit>()
            var chunkTwoStarted = false
            val started = mutableListOf<ViewerMediaKey>()
            val owner = testViewerOwner(
                savedStateHandle = SavedStateHandle(),
                mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, hold ->
                    started += media.key
                    if (media.key.mediaIndex == 1) {
                        chunkOneDone.complete(Unit)
                        allowChunkTwoCheck.await()
                        hold()
                        chunkTwoStarted = true
                    }
                    ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
                },
                scopeOverride = this,
            )
            owner.replaceSession(session("gif-restart-hold", listOf(post("g", media = listOf(gif("0.gif"), gif("1.gif"), image("2.jpg"))))))
            val currentSession = requireNotNull(owner.state.value.session)
            val keys = owner.state.value.currentPage?.media.orEmpty().map { it.key }

            owner.onAction(queue(keys[1]))
            runCurrent()
            assertTrue(started.isEmpty())

            owner.onAction(ViewerAction.MediaReady(currentSession, keys[0], 0L, ready = true))
            runCurrent()
            assertTrue(chunkOneDone.isCompleted)
            assertEquals(listOf(keys[1]), started)

            owner.onAction(ViewerAction.MediaReady(currentSession, keys[0], 0L, ready = false))
            runCurrent()
            assertFalse(owner.state.value.currentMedia!!.ready)
            allowChunkTwoCheck.complete(Unit)
            runCurrent()
            assertFalse("running neighbour GIF prefetch must pause while replacement loads", chunkTwoStarted)

            owner.onAction(queue(keys[1], keys[2]))
            runCurrent()
            assertTrue("firstMediaShown stays latched for non-GIF prefetch", keys[2] in started)
            assertFalse(chunkTwoStarted)

            owner.onAction(ViewerAction.MediaReady(currentSession, keys[0], 0L, ready = true))
            runCurrent()
            assertTrue(chunkTwoStarted)
        }
}
