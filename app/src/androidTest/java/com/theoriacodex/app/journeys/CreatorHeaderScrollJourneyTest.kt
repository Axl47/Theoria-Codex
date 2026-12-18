package com.theoriacodex.app.journeys

import android.content.pm.ActivityInfo
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Test

class CreatorHeaderScrollJourneyTest : AppJourneyFixture() {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test
    fun theCreatorHeaderScrollsAwayWithItsPostsAndTheBarComesBackOnScrollUp_adr_0323() {
        openCreatorPage(RECENT_SEARCH)
        waitFor("the bar and the tag chips show at the top") { backShown() && chipShown() }

        repeat(3) { drag(up = true) }
        waitFor("the bar and the tag chips scrolled away") { !backShown() && !chipShown() }

        drag(up = false, fraction = 0.15f)
        waitFor("a short scroll up brings the bar back") { backShown() }
        waitFor("the tag chips stay with the top of the posts") { !chipShown() }
    }

    @Test
    fun aRotationKeepsTheCreatorPageScrolledPastItsHeader_adr_0323() {
        openCreatorPage(RECENT_SEARCH)
        waitFor("the tag chips show at the top") { chipShown() }
        repeat(3) { drag(up = true) }
        waitFor("the tag chips scrolled away") { !chipShown() }

        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        waitFor("landscape still shows posts past the header") { device.displayWidth > device.displayHeight && !chipShown() }
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        waitFor("portrait still shows posts past the header") {
            device.displayWidth < device.displayHeight && !chipShown()
        }
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    private fun backShown() = compose.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty()

    private fun chipShown() = CHIPS.any { chip -> compose.onAllNodesWithText(chip).fetchSemanticsNodes().any { it.boundsInRoot.height > 0f } }

    private fun drag(up: Boolean, fraction: Float = 0.45f) {
        val x = device.displayWidth / 2
        val middle = device.displayHeight * 0.6f
        val distance = device.displayHeight * fraction / 2
        val (from, to) = if (up) middle + distance to middle - distance else middle - distance to middle + distance
        device.swipe(x, from.toInt(), x, to.toInt(), DRAG_STEPS)
        compose.waitForIdle()
    }

    private companion object {
        const val RECENT_SEARCH = "journey:creator-header"
        val CHIPS = listOf("landscape", "multi", "pixiv_seed", "blue", "green")
        const val DRAG_STEPS = 30
    }
}
