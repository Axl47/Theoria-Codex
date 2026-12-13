package com.theoriacodex.app.journeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import org.junit.Test

class SettingsNavigationJourneyTest : AppJourneyFixture() {
    @Test
    fun searchOpensTheAppLockControlWithoutChangingIt() {
        launch()
        activate(compose.onNodeWithTag("Search bar"))
        val input = compose.onNodeWithTag("Search query input")
        activate(input)
        input.performTextInput("fingerprint")
        activate(compose.onNodeWithText("App lock"))
        val lock = compose.onNode(hasText("App lock") and isToggleable())
        waitFor("Settings shows the App lock switch") { lock.isDisplayed() }
        lock.assertIsOff()
        activate(compose.onNodeWithContentDescription("Back"))
        waitFor("back returns to Search") { compose.onNodeWithTag("Search bar").isDisplayed() }
    }

    @Test
    fun searchAndControlsShareTheSamePreferenceAcrossRelaunch() {
        launch()
        openSettings()
        activate(compose.onNodeWithText("Recommendation profile"))
        compose.onNodeWithText("New profile").assertIsDisplayed()
        pressSystemBack()
        activate(compose.onNodeWithContentDescription("Search settings"))
        compose.onNode(hasSetTextAction()).performTextInput("instant")
        val seek = compose.onNodeWithText("Seek while dragging")
        waitFor("search finds seeking by its old name") { seek.isDisplayed() }
        seek.assertIsOff()
        activate(seek)
        waitFor("seeking is enabled") { seek.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.On }
        coldGraphRelaunch()
        openSettings()
        activate(compose.onNodeWithText("Controls"))
        waitFor("controls show the saved preference") { seek.isDisplayed() }
        seek.assertIsOn()
    }
}
