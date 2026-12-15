package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.gif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.queue
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaError
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerPageOutcomeHoldTest {
    @Test
    fun `a GIF hold ends at once on a page that already failed (ADR 0226)`() = runTest {
        val started = mutableListOf<ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                started += media.key
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("failed-neighbour", listOf(post("shown"), post("broken"), post("gif", media = listOf(gif("next.gif"))))))
        val session = requireNotNull(owner.state.value.session)
        val (shown, broken, next) = owner.state.value.pages.map { page -> page.media.single().key }
        owner.onAction(ViewerAction.MediaReady(session, shown, 0L))
        owner.onAction(ViewerAction.MediaFailed(session, ViewerMediaError.Recoverable(broken, "failed"), 0L))

        owner.onAction(ViewerAction.SelectPage(1))
        owner.onAction(queue(next))
        runCurrent()

        assertEquals(listOf(next), started)
        owner.clearSession()
    }
}
