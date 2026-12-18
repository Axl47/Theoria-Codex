package com.theoriacodex.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
        var settledTab by mutableStateOf(TopLevelDestination.Search)
        var drawing by mutableStateOf<TopLevelDestination?>(null)
        var reports = 0
        compose.activity.fullyDrawnReporter.addOnReportDrawnListener { reports++ }
        compose.setContent {
            ReportsLaunchContent({ settledTab }) { drawing?.let { ReportLaunchContent(it) } }
        }
        fun assertReports(expected: Int, settled: TopLevelDestination, draws: TopLevelDestination) {
            compose.runOnIdle {
                settledTab = settled
                drawing = draws
            }
            drawFrame()
            compose.runOnIdle { assertEquals("resting on $settled, $draws drew", expected, reports) }
        }

        assertReports(0, settled = TopLevelDestination.ForYou, draws = TopLevelDestination.ForYou)
        assertReports(0, settled = TopLevelDestination.ForYou, draws = TopLevelDestination.Search)
        assertReports(1, settled = TopLevelDestination.Search, draws = TopLevelDestination.Search)
    }

    private fun drawFrame() {
        compose.runOnIdle { compose.activity.window.decorView.viewTreeObserver.dispatchOnDraw() }
        compose.waitForIdle()
    }
}
