package com.theoriacodex.app.ui

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TabBackHandlerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `back reaches a tab's handler only while that tab is shown`() {
        var shown by mutableStateOf(false)
        var backs = 0
        lateinit var dispatcher: OnBackPressedDispatcher
        compose.setContent {
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CompositionLocalProvider(LocalTabShown provides { shown }) {
                TabBackHandler { backs++ }
            }
        }

        compose.runOnIdle { assertFalse(dispatcher.hasEnabledCallbacks()) }
        compose.runOnIdle { shown = true }
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @Test fun `back passes over a covered screen, also inside its tabs (ADR 0350)`() {
        var covered by mutableStateOf(false)
        val backs = mutableListOf<String>()
        lateinit var dispatcher: OnBackPressedDispatcher
        compose.setContent {
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            BackHandler { backs += "shell" }
            CompositionLocalProvider(LocalScreenCovered provides { covered }) {
                ScreenBackHandler { backs += "screen" }
                TabBackHandler { backs += "tab" }
            }
        }

        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle { covered = true }
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle { covered = false }
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(listOf("tab", "shell", "tab"), backs) }
    }
}
