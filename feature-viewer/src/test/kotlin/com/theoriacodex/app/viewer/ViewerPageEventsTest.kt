package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.viewer.ViewerOwnerTestData.gif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerPageEventsTest {
    private val owner = testViewerOwner()
    private val sent = mutableListOf<ViewerAction>()
    private val host = ViewerScreenHost(onAction = { sent += it; owner.onAction(it) })

    @Test fun `a page's completion carries only what its renderer was built with, so A to B to A never moves A before its own dwell (ADR 0259)`() {
        owner.replaceSession(session("events", listOf("a", "b", "c").map { post(it, media = listOf(gif("$it.gif"))) }))
        owner.onAction(ViewerAction.SetSlideshow(true))
        val a = currentPageEvents()
        a.onReady()
        a.onPlaybackLooped()
        val fromFirstVisit = sent.last()

        owner.onAction(ViewerAction.SelectPage(1))
        currentPageEvents().onReady()
        owner.onAction(ViewerAction.SelectPage(0))
        a.onReady()
        val restarts = owner.state.value.controls.playback.restartRequest
        a.onPlaybackCompleted()
        a.onPlaybackLooped()

        assertEquals("the same renderer sends the same completion on every visit", fromFirstVisit, sent.last())
        assertEquals("a completion inside the revisit's dwell never moves A", "a", owner.state.value.currentPage?.post?.id?.sourcePostId)
        assertTrue(owner.state.value.controls.slideshow)
        assertEquals("a one-shot end inside the dwell replays", restarts + 1, owner.state.value.controls.playback.restartRequest)
    }

    private fun currentPageEvents(): ViewerRendererEvents {
        val state = owner.state.value
        val media = requireNotNull(state.currentMedia)
        val input = ViewerPageEventsInput(state.session, media.key, media.loadGeneration, requireNotNull(state.currentPage).post, media.ref, state.series, clipping = false)
        return host.pageEvents(input) {}
    }
}
