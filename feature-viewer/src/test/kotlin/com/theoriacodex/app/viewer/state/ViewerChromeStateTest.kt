package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.video
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerChromeStateTest {
    private val session = ViewerSessionIdentity("chrome")
    private val posts = listOf(post("a"), post("b"))
    private val clip = post("clip", media = listOf(video("clip.mp4")))
    private var now = 0L

    private data class Viewer(val state: ViewerUiState, val chrome: ViewerChromeState = ViewerChromeState())

    private val opened = Viewer(createViewerUiState(session, posts))
    private val hidden = opened.act(ViewerAction.SetChromeVisible(false))
    private val channel = opened.act(ViewerAction.SetSlideshow(true))

    private fun Viewer.act(action: ViewerAction): Viewer =
        reduceViewer(state, chrome, action, now).let { Viewer(it.reduction.state, it.chrome) }

    private val Viewer.visible get() = chrome.visible

    @Test fun `showing and hiding the controls leaves the Viewer state alone (ADR 0289)`() {
        val toggled = opened.act(ViewerAction.ToggleChrome)
        assertFalse(toggled.visible)
        assertSame(opened.state, toggled.state)
        assertTrue(toggled.act(ViewerAction.ToggleChrome).visible)

        assertFalse(opened.act(ViewerAction.SetChromeVisible(false)).act(ViewerAction.SetChromeVisible(false)).visible)
        assertTrue(hidden.act(ViewerAction.SetChromeVisible(true)).act(ViewerAction.SetChromeVisible(true)).visible)
        assertSame(opened.state, hidden.act(ViewerAction.SetChromeVisible(true)).state)
    }

    @Test fun `hiding the controls closes a panel that lives in them (ADR 0289)`() {
        val playback = Viewer(createViewerUiState(session, listOf(clip))).act(ViewerAction.ShowPanel(ViewerPanel.PLAYBACK_SETTINGS))
        listOf(ViewerAction.ToggleChrome, ViewerAction.SetChromeVisible(false)).forEach { hide ->
            val closed = playback.act(hide)
            assertNull("$hide", closed.state.controls.panel)
            assertNull("showing them again never reopens it", closed.act(ViewerAction.ToggleChrome).state.controls.panel)
        }
        assertEquals(ViewerPanel.PLAYBACK_SETTINGS, playback.act(ViewerAction.SetChromeVisible(true)).state.controls.panel)

        val info = opened.act(ViewerAction.ShowPanel(ViewerPanel.INFO))
        assertSame("a panel outside the controls stays", info.state, info.act(ViewerAction.ToggleChrome).state)
    }

    @Test fun `a slideshow hides the controls when it starts, not while it runs (ADR 0289)`() {
        assertFalse(channel.visible)
        val shown = channel.act(ViewerAction.SetChromeVisible(true))
        assertTrue(shown.visible)
        assertTrue("already running", shown.act(ViewerAction.SetSlideshow(true)).visible)
    }

    @Test fun `a slideshow that stops for any reason brings the controls back (ADR 0289)`() {
        val ready = channel.act(requireNotNull(channel.state.currentMedia).let { ViewerAction.MediaReady(session, it.key, it.loadGeneration) })
        listOf(ViewerAction.SetSlideshow(false), ViewerAction.Pause, ViewerAction.PrepareDismiss).forEach { stop ->
            assertTrue("$stop", ready.act(stop).visible)
        }

        var ended = Viewer(createViewerUiState(session, posts.take(1))).act(ViewerAction.SetSlideshow(true))
        now = VIEWER_CHANNEL_LOAD_MS
        ended = ended.act(ViewerAction.AdvanceDue(ended.state.visit))
        assertEquals("the end of the list", false to true, ended.state.controls.slideshow to ended.visible)
    }

    @Test fun `a slideshow that starts and stops in one step leaves the controls showing (ADR 0289)`() {
        val broken = (0..5).map { post("broken-$it") }
        val failed = broken.fold(Viewer(createViewerUiState(session, broken)).act(ViewerAction.SetChromeVisible(false))) { viewer, post ->
            viewer.act(ViewerAction.MediaFailed(session, ViewerMediaError.Recoverable(ViewerMediaKey(post.id, 0), "x"), 0L))
        }
        val started = failed.act(ViewerAction.SetSlideshow(true))
        assertEquals(false to true, started.state.controls.slideshow to started.visible)
    }

    @Test fun `unlocking shows the controls and locking leaves them as they were (ADR 0289)`() {
        val episode = Viewer(createViewerUiState(session, posts, series = ViewerSeries.Watching()))
        val locked = episode.act(ViewerAction.SetLocked(true))
        assertTrue(locked.state.controls.locked && locked.visible)
        assertTrue(locked.act(ViewerAction.SetChromeVisible(false)).act(ViewerAction.SetLocked(false)).visible)
        assertFalse(episode.act(ViewerAction.SetChromeVisible(false)).act(ViewerAction.SetLocked(true)).visible)
    }

    @Test fun `a clip shows the controls only when it can start (ADR 0289)`() {
        val episode = post("e1", media = listOf(ImageRef(null, null, "video/mp4", streams = listOf(MediaStream("https://video.test/e1.m3u8", "1080p")))))
        val watching = Viewer(createViewerUiState(session, listOf(episode), series = ViewerSeries.Watching()), ViewerChromeState(visible = false))
        assertTrue(watching.act(ViewerAction.StartClip).visible)
        assertFalse(hidden.act(ViewerAction.StartClip).visible)
    }

    @Test fun `another session starts with the controls shown unless it starts as a Channel (ADR 0289)`() {
        fun open(id: String, channel: Boolean = false) = ViewerAction.ReplaceSession(ViewerSessionIdentity(id), posts, startsChannel = channel)
        assertTrue(hidden.act(open("other")).visible)
        assertTrue(channel.act(open("other")).visible)
        assertFalse(opened.act(open("played", channel = true)).visible)
        assertFalse(channel.act(open("played", channel = true)).visible)
    }

    @Test fun `the same session delivered again leaves the controls as they were (ADR 0289)`() {
        val again = ViewerAction.ReplaceSession(session, posts + post("c"), startsChannel = true)
        assertFalse(hidden.act(again).visible)
        assertTrue(opened.act(again).visible)
        assertFalse(channel.act(again).visible)
        assertTrue(channel.act(again).state.controls.slideshow)
    }

    @Test fun `without a session no action moves the controls (ADR 0289)`() {
        val empty = Viewer(ViewerUiState.Empty, ViewerChromeState(visible = false))
        listOf(ViewerAction.ToggleChrome, ViewerAction.SetChromeVisible(true), ViewerAction.SetLocked(false), ViewerAction.SetSlideshow(true)).forEach {
            assertFalse("$it", empty.act(it).visible)
        }
    }
}
