package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.viewer.state.ViewerAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `controls follow chrome and transition state across recomposition`() {
        val actions = mutableListOf<ViewerAction>()
        val onAction: (ViewerAction) -> Unit = { actions += it }
        val screen = ViewerScreenState()
        val chromeVisible = mutableStateOf(true)
        val opening = mutableStateOf(false)
        val returning = mutableStateOf(false)
        lateinit var controls: ViewerControls
        compose.setContent {
            controls = rememberViewerControls(onAction, screen, false, chromeVisible, opening.value, returning.value, mutableStateOf(false))
        }

        fun interact(): List<ViewerAction> {
            actions.clear()
            compose.runOnIdle { controls.markInteraction() }
            return actions.toList()
        }

        assertEquals("visible chrome stays as it is", emptyList<ViewerAction>(), interact())
        compose.runOnIdle { chromeVisible.value = false }
        assertEquals("hidden chrome opens", listOf<ViewerAction>(ViewerAction.ToggleChrome), interact())
        compose.runOnIdle { opening.value = true }
        assertEquals("an opening Viewer keeps chrome closed", emptyList<ViewerAction>(), interact())
        compose.runOnIdle {
            opening.value = false
            returning.value = true
        }
        assertEquals("a returning Viewer keeps chrome closed", emptyList<ViewerAction>(), interact())
        assertEquals(4, screen.activityClock.ticks)
        actions.clear()
        compose.runOnIdle {
            returning.value = false
            controls.markPassiveInteraction()
        }
        compose.runOnIdle { assertEquals("navigation leaves hidden chrome closed", emptyList<ViewerAction>(), actions.toList()) }
        assertEquals(5, screen.activityClock.ticks)
    }

    @Test fun `a scrub hides again only the chrome it had to show`() {
        val actions = mutableListOf<ViewerAction>()
        val screen = ViewerScreenState()
        fun controls(chromeVisible: Boolean) =
            ViewerControls({ actions += it }, screen, overviewVisible = false, chromeVisible = mutableStateOf(chromeVisible), opening = false, returning = false, closing = mutableStateOf(false))

        controls(chromeVisible = false).run { beginScrub(); endScrub() }
        assertEquals(listOf(ViewerAction.ToggleChrome, ViewerAction.SetChromeVisible(false)), actions)

        actions.clear()
        controls(chromeVisible = true).run { beginScrub(); endScrub() }
        assertEquals(emptyList<ViewerAction>(), actions)
    }

    @Test fun `touching the timeline stops a Channel (ADR 0259)`() {
        val actions = mutableListOf<ViewerAction>()
        val controls = ViewerControls({ actions += it }, ViewerScreenState(), overviewVisible = false, chromeVisible = mutableStateOf(true), opening = false, returning = false, closing = mutableStateOf(false))

        controls.onTimelineInteractionChanged(true)
        controls.onTimelineInteractionChanged(false)

        assertEquals(listOf<ViewerAction>(ViewerAction.SetSlideshow(false)), actions)
    }

    @Test fun `dismissal closes every surface once`() {
        val actions = mutableListOf<ViewerAction>()
        val controls = ViewerControls(actions::add, ViewerScreenState(), overviewVisible = true, chromeVisible = mutableStateOf(true), opening = false, returning = false, closing = mutableStateOf(false))

        controls.requestDismiss()
        controls.requestDismiss()

        assertEquals(
            listOf<ViewerAction>(ViewerAction.PrepareDismiss),
            actions,
        )
    }
}
