package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerChromeOwnerTest {
    @get:Rule val compose = createComposeRule()
    private val owner = testViewerOwner()
    private val posts = listOf(post("a"), post("b"))

    @Test fun `a chrome toggle publishes no new Viewer state (ADR 0289)`() {
        owner.replaceSession(session("toggle", posts))
        val before = owner.state.value
        listOf(ViewerAction.ToggleChrome, ViewerAction.ToggleChrome, ViewerAction.SetChromeVisible(false)).forEach { action ->
            owner.onAction(action)
            assertSame("$action", before, owner.state.value)
        }
        assertFalse(owner.chrome.value.visible)
    }

    @Test fun `the controls a rotated Viewer shows are the ones it had (ADR 0289)`() {
        val shown = session("rotated", posts)
        owner.replaceSession(shown)
        owner.onAction(ViewerAction.ToggleChrome)
        owner.replaceSession(shown)
        assertFalse(owner.chrome.value.visible)

        owner.replaceSession(session("next", posts))
        assertTrue(owner.chrome.value.visible)
    }

    @Test fun `a session that starts as a Channel opens without the controls (ADR 0289)`() {
        owner.replaceSession(session("played", posts).copy(startsChannel = true))
        assertTrue(owner.state.value.controls.slideshow)
        assertFalse(owner.chrome.value.visible)
    }

    @Test fun `a cleared session hides the controls over the picture it keeps and resets them without one (ADR 0289)`() {
        owner.replaceSession(session("left", posts))
        owner.clearSession(retainPresentation = true)
        assertFalse(owner.chrome.value.visible)
        owner.clearSession()
        assertTrue(owner.chrome.value.visible)
    }

    @Test fun `starting a slideshow never shows a frame with the slideshow running and the controls up (ADR 0289)`() {
        owner.replaceSession(session("slideshow", posts))
        val frames = framesOf({ it.controls.slideshow }) { owner.onAction(ViewerAction.SetSlideshow(true)) }
        assertEquals(listOf(false to true, true to false), frames)
    }

    @Test fun `unlocking never shows a frame unlocked with the controls still hidden (ADR 0289)`() {
        owner.replaceSession(session("episode", posts).copy(series = ViewerSeries.Watching()))
        owner.onAction(ViewerAction.SetLocked(true))
        owner.onAction(ViewerAction.SetChromeVisible(false))
        val frames = framesOf({ it.controls.locked }) { owner.onAction(ViewerAction.SetLocked(false)) }
        assertEquals(listOf(true to false, false to true), frames)
    }

    private fun framesOf(fact: (ViewerUiState) -> Boolean, change: () -> Unit): List<Pair<Boolean, Boolean>> {
        val frames = mutableListOf<Pair<Boolean, Boolean>>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val state by owner.state.collectAsStateWithLifecycle()
            val chrome by owner.chrome.collectAsStateWithLifecycle()
            val frame = fact(state) to chrome.visible
            SideEffect { frames += frame }
        }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread(change)
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        return frames
    }

    private companion object {
        const val FRAMES = 4
    }
}
