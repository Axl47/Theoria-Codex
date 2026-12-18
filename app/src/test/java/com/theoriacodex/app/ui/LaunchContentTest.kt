package com.theoriacodex.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LaunchContentTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `the launch reports once, and only for the tab restored at startup (ADR 0213)`() {
        var homeTab by mutableStateOf(TopLevelDestination.Search)
        var settledTab by mutableStateOf(TopLevelDestination.Search)
        var drawing by mutableStateOf<TopLevelDestination?>(null)
        var reports = 0
        compose.activity.fullyDrawnReporter.addOnReportDrawnListener { reports++ }
        compose.setContent {
            ReportsLaunchContent({ homeTab }, { settledTab }) { drawing?.let { ReportLaunchContent(it) } }
        }

        compose.runOnIdle {
            homeTab = TopLevelDestination.ForYou
            settledTab = TopLevelDestination.ForYou
            drawing = TopLevelDestination.ForYou
        }
        drawFrame()
        compose.runOnIdle {
            assertEquals(0, reports)
            settledTab = TopLevelDestination.Search
            drawing = TopLevelDestination.Search
        }

        drawFrame()
        compose.runOnIdle { assertEquals(1, reports) }
    }

    private fun drawFrame() {
        compose.runOnIdle { compose.activity.window.decorView.viewTreeObserver.dispatchOnDraw() }
        compose.waitForIdle()
    }
}
