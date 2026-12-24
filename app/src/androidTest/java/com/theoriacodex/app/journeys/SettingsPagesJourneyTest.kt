package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.theoriacodex.app.library.LIBRARY_SETTINGS_TAG
import org.junit.Test

class SettingsPagesJourneyTest : SeriesJourneyFixture() {
    @Test
    fun backRetracesSitesPagesAndAHalfTypedSiteSurvivesARecreation_adr_0350() {
        launch()
        openSettings()
        activate(compose.onNodeWithText(SITES))
        activate(compose.onNodeWithContentDescription("Add site"))
        val address = compose.onNode(hasSetTextAction() and hasText("Site address"))
        waitFor("the Add form opens") { address.isDisplayed() }
        address.performTextInput(TYPED)
        scenario.recreate()
        waitFor("the typed address survives") { compose.onNodeWithText(TYPED).isDisplayed() }

        activate(compose.onNodeWithContentDescription("Back"))
        openAndLeave("Pixiv", "Settings / $SITES / Pixiv", "Settings / $SITES")
        activate(compose.onNodeWithContentDescription("Add site"))
        waitFor("a new form starts empty") { address.isDisplayed() && !compose.onNodeWithText(TYPED).isDisplayed() }
        activate(compose.onNodeWithContentDescription("Back"))
        waitFor("Sites is back") { compose.onNodeWithText("Settings / $SITES").isDisplayed() }
        pressSystemBack()
        waitFor("Settings is back") { compose.onNodeWithText("Recommendation profile").isDisplayed() }
        pressSystemBack()
        waitFor("Library is back") { compose.onNodeWithTag(LIBRARY_SETTINGS_TAG).isDisplayed() }
    }

    @Test
    fun backRetracesExtensionsPagesOneAtATime() {
        launch()
        openSettings()
        activate(compose.onNodeWithText("Extensions"))
        activate(compose.onNodeWithText("Add repo"))
        waitFor("the repo question opens on Repos") { compose.onNodeWithText("Repo URL").isDisplayed() }
        activate(compose.onNodeWithText("Cancel"))
        waitFor("Repos stays") { compose.onNodeWithText("Extensions / Repos").isDisplayed() }
        pressSystemBack()
        waitFor("Extensions is back") { compose.onNodeWithText("No extensions installed").isDisplayed() }
        pressSystemBack()
        waitFor("Settings is back") { compose.onNodeWithText("Recommendation profile").isDisplayed() }
    }

    private fun openAndLeave(row: String, path: String, parent: String) {
        activate(compose.onNodeWithText(row))
        waitFor("$row opens") { compose.onNodeWithText(path).isDisplayed() }
        pressSystemBack()
        waitFor("$parent is back") { compose.onNodeWithText(parent).isDisplayed() }
    }

    private companion object {
        const val SITES = "Sites & accounts"
        const val TYPED = "booru.example"
    }
}
