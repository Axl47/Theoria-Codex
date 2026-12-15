package com.theoriacodex.app.viewer.state

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerLifecycleTest {
    private val session = ViewerSessionIdentity(value = "lifecycle", queryHash = "query")
    private val posts = listOf(post("a"), post("b"))
    private val opened = createViewerUiState(session, posts)

    @Test
    fun `closing starts with PrepareDismiss and ends only with a new session (ADR 0288)`() {
        assertFalse(opened.closing)
        assertFalse(ViewerUiState.Empty.act(ViewerAction.PrepareDismiss).closing)
        val closing = opened.act(ViewerAction.PrepareDismiss)
        assertTrue(closing.closing)
        assertEquals(closing, closing.act(ViewerAction.PrepareDismiss))

        val still = closing.act(ViewerAction.Dismiss).act(ViewerAction.SelectPage(1)).act(ViewerAction.Play)
            .act(ViewerAction.AppendPosts(session, listOf(post("c"))))
        assertTrue(still.closing)
        assertFalse(still.act(ViewerAction.ReplaceSession(session.copy(value = "other"), posts)).closing)
    }

    @Test
    fun `a session delivered again while closing keeps the Viewer closing (ADR 0288)`() {
        val again = ViewerAction.ReplaceSession(session, posts + post("c"))

        assertTrue(opened.act(ViewerAction.PrepareDismiss).act(again).closing)
        assertFalse(opened.act(again).closing)
    }

    @Test
    fun `the picture kept for a leaving Viewer is closing, paused, and keeps its stream (ADR 0288)`() {
        val shown = opened.act(ViewerAction.SelectPage(1)).act(ViewerAction.ShowPanel(ViewerPanel.INFO)).copy(
            blockers = setOf(ViewerBlocker.HIDDEN),
        )
        val kept = shown.closingPresentation()

        assertTrue(kept.closing)
        assertNull(kept.session)
        assertEquals(shown.pages, kept.pages)
        assertEquals(shown.stream, kept.stream)
        assertEquals(1, kept.currentPageIndex)
        assertEquals(shown.visit, kept.visit)
        assertEquals(shown.blockers, kept.blockers)
        assertTrue(shown.controls.playback.playing)
        assertFalse(kept.controls.playback.playing)
        assertFalse(kept.controls.chromeVisible)
        assertFalse(kept.controls.slideshow)
        assertNull(kept.controls.panel)
        assertFalse(kept.act(ViewerAction.ReplaceSession(session, posts)).closing)
    }

    private fun ViewerUiState.act(action: ViewerAction): ViewerUiState = reduceViewerState(this, action).state

    private fun post(id: String): Post {
        val media = ImageRef(url = "https://media.example/$id.mp4", localPath = null, mime = "video/mp4")
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = media, full = media, media = listOf(media), pageUrl = null,
            width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
        )
    }
}
