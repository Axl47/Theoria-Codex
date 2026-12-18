package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.ViewerOwnerTestData.video
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerPrefetchNetworkTest {
    @Test
    fun `a network change warms the next video again for the rendition its page will play (ADR 0322)`() = runTest {
        val started = mutableListOf<Pair<ViewerMediaKey, Boolean>>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, request, _, _ ->
                started += media.key to request.metered
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("network-flip", listOf(post("clips", media = (0..1).map { index -> video("$index.mp4") }))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        fun queue(metered: Boolean) {
            owner.onAction(viewerPrefetchAction(owner.state.value.pages, current = keys[0], swipeTarget = null, metered = metered))
            runCurrent()
        }

        queue(metered = true)
        queue(metered = true)
        queue(metered = false)
        queue(metered = false)

        assertEquals(listOf(keys[1] to true, keys[1] to false), started)
    }
}
