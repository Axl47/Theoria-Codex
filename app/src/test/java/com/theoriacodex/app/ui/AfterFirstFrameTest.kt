package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AfterFirstFrameTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `startup cleanup waits for the first frame (ADR 0016)`() {
        var runs = 0
        compose.mainClock.autoAdvance = false

        compose.setContent { AfterFirstFrame(Unit) { runs++ } }

        assertEquals(0, runs)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, runs)
    }
}
