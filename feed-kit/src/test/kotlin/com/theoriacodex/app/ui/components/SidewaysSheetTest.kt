package com.theoriacodex.app.ui.components

import android.content.res.Configuration
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w891dp-h411dp-land-mdpi")
class SidewaysSheetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a sheet that ends just under the status bar comes to rest after an upward swipe (ADR 0353)`() {
        lateinit var sheet: View
        compose.setContent {
            ExpandedBottomSheet(onDismiss = {}) {
                sheet = LocalView.current
                Box(Modifier.fillMaxWidth().height(329.dp).testTag("content"))
            }
        }
        compose.runOnIdle {
            val statusBar = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0)).build()
            ViewCompat.dispatchApplyWindowInsets(sheet, statusBar)
        }
        val resting = top()

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("content").performTouchInput { swipeUp() }
        compose.mainClock.advanceTimeBy(2_000)

        repeat(12) {
            assertEquals(resting, top())
            compose.mainClock.advanceTimeByFrame()
        }
    }

    @Test
    fun `turning the phone reaches the content of an open sheet (ADR 0353)`() {
        val turned = mutableIntStateOf(Configuration.ORIENTATION_PORTRAIT)
        var seen = Configuration.ORIENTATION_UNDEFINED
        compose.setContent {
            val screen = Configuration(LocalConfiguration.current).apply { orientation = turned.intValue }
            CompositionLocalProvider(LocalConfiguration provides screen) {
                ExpandedBottomSheet(onDismiss = {}) { seen = LocalConfiguration.current.orientation }
            }
        }
        for (orientation in listOf(Configuration.ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_PORTRAIT)) {
            compose.runOnIdle { turned.intValue = orientation }
            compose.runOnIdle { assertEquals(orientation, seen) }
        }
    }

    private fun top(): Dp = compose.onNodeWithTag("content").getUnclippedBoundsInRoot().top
}
