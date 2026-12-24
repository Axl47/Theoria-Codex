package com.theoriacodex.app.settings.sites

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.customsites.BuiltInSiteSummary
import com.theoriacodex.app.customsites.BuiltInTestResult
import com.theoriacodex.app.customsites.CustomSiteAvailability
import com.theoriacodex.app.customsites.CustomSiteMutation
import com.theoriacodex.app.settings.BuiltInAccounts
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.source.ProbeFailure
import com.theoriacodex.domain.source.ProtocolFamily
import com.theoriacodex.domain.source.SiteProbeResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h891dp")
class CustomSitesScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun show(controller: FakeCustomSitesController, accountControls: @Composable (SourceKey) -> Unit = {}) {
        val owner = CustomSitesViewModel(controller, siteChecks(controller))
        val accounts = BuiltInAccounts(summary = { null }, controls = accountControls)
        compose.setContent {
            val state by owner.state.collectAsStateWithLifecycle()
            var builtIn by remember { mutableStateOf<SourceKey?>(null) }
            val open = builtIn
            MaterialTheme {
                when {
                    state.form != null -> SiteFormScreen(state, owner::onAction)
                    open != null -> BuiltInSiteScreen(state, open, accounts, owner::onAction, onBack = { builtIn = null })
                    else -> CustomSitesScreen(state, accounts, owner::onAction, onOpenBuiltIn = { builtIn = it }, onBack = {})
                }
            }
        }
    }

    @Test
    fun `adding a site probes it, confirms its name and lists it`() {
        val controller = FakeCustomSitesController().apply {
            onProbe = { supported("danbooru.example", ProtocolFamily.DANBOORU, label = "Example Booru") }
        }
        show(controller)
        compose.onNodeWithText("No added sites").assertExists()
        compose.onNodeWithContentDescription("Add site").performClick()

        compose.onNodeWithText("Site address").performTextInput("https://danbooru.example/posts?tags=cat")
        compose.onNodeWithText("Check site").performClick()

        compose.onNodeWithText("Found a Danbooru site.").assertExists()
        compose.onNodeWithText("Example Booru").assertExists()
        compose.onNode(isToggleable()).assertIsOff()
        compose.onNode(hasText("Add site") and hasClickAction()).performClick()

        compose.onNodeWithText("Example Booru").assertExists()
        compose.onNodeWithText("danbooru.example · Danbooru · Ready").assertExists()
        assertEquals("https://danbooru.example/posts?tags=cat", controller.probes.single().input)
    }

    @Test
    fun `adding a site seen before asks to reconnect, and Cancel keeps it unsaved`() {
        val controller = FakeCustomSitesController().apply {
            onProbe = { supported("danbooru.example", ProtocolFamily.DANBOORU, label = "Example Booru") }
            onAdd = { draft ->
                if (draft.confirmReconnect) CustomSiteMutation.Success else CustomSiteMutation.ReconnectConfirmationNeeded("danbooru.example")
            }
        }
        show(controller)
        compose.onNodeWithContentDescription("Add site").performClick()
        compose.onNodeWithText("Site address").performTextInput("https://danbooru.example")
        compose.onNodeWithText("Check site").performClick()
        compose.onNode(hasText("Add site") and hasClickAction()).performClick()

        compose.onNodeWithText("Reconnect site?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reconnect site?").assertDoesNotExist()

        compose.onNode(hasText("Add site") and hasClickAction()).performClick()
        compose.onNodeWithText("Reconnect").performClick()

        compose.onNodeWithText("danbooru.example · Danbooru · Ready").assertExists()
    }

    @Test
    fun `a site needing keys asks for a masked API key`() {
        val controller = FakeCustomSitesController(
            listOf(site(availability = CustomSiteAvailability.NEEDS_CREDENTIALS)),
        )
        show(controller)
        compose.onNodeWithText("safebooru.org · Gelbooru 0.2 · Needs API key").assertExists()
        compose.onNodeWithContentDescription("Re-test Safebooru").assertExists()
        compose.onNodeWithText("Safebooru").performClick()
        compose.onNodeWithText("User ID").assertExists()
        compose.onNode(hasText("API key") and hasSetTextAction()).performTextInput("secret")
        compose.onNodeWithText("••••••").assertExists()
    }

    @Test
    fun `removing a site hides it at once with Undo in its row`() {
        val controller = FakeCustomSitesController(listOf(site()))
        show(controller)
        compose.onNodeWithText("Safebooru").performClick()
        compose.onNodeWithText("Remove site").performScrollTo().performClick()

        compose.onNodeWithText("Removed Safebooru").assertExists()
        compose.onNodeWithText("Undo").performClick()

        compose.onNodeWithText("Safebooru").assertExists()
        assertEquals(emptyList<String>(), controller.removals)
    }

    @Test
    fun `a re-test blocked by a challenge offers browser verification`() {
        val controller = FakeCustomSitesController(listOf(site())).apply {
            onRetest = { SiteProbeResult.Unreachable(address("safebooru.org"), ProbeFailure.BLOCKED) }
        }
        show(controller)
        compose.onNodeWithText("Verify in browser").assertDoesNotExist()

        compose.onNodeWithContentDescription("Re-test Safebooru").performClick()

        compose.onNodeWithText(unreachableMessage("safebooru.org", ProbeFailure.BLOCKED)).assertExists()
        compose.onNodeWithText("Verify in browser").assertExists()
    }

    @Test
    fun `a site proven to work shows the check mark on its row and offers a browser check only once it is not`() {
        val controller = FakeCustomSitesController(listOf(site()))
        controller.workingSourceIds.value = setOf("custom_safebooru_org")
        show(controller)
        compose.onNodeWithContentDescription("Working").assertExists()
        compose.onNodeWithText("Working").assertDoesNotExist()

        compose.onNodeWithText("Safebooru").performClick()

        compose.onNodeWithText("Browser check").assertDoesNotExist()
        compose.onNodeWithText("Verify in browser").assertDoesNotExist()

        controller.workingSourceIds.value = emptySet()

        compose.onNodeWithText("Browser check").assertExists()
        compose.onNodeWithText("Verify in browser").assertExists()
    }

    @Test
    fun `a working built-in source's page shows its host, Working and Re-test, and no browser check`() {
        val iwara = BuiltInSiteSummary(SourceKey.IWARA, "Iwara", "www.iwara.tv", working = true, needsVerification = false)
        val controller = FakeCustomSitesController().apply {
            builtInSites.value = listOf(iwara)
            onTestBuiltIn = { BuiltInTestResult.DOWN }
        }
        show(controller)
        compose.onNodeWithContentDescription("Re-test Iwara").assertExists()

        compose.onNodeWithText("Iwara").performClick()

        compose.onNodeWithText("www.iwara.tv").assertExists()
        compose.onNodeWithContentDescription("Working").assertExists()
        compose.onNodeWithText("Verify in browser").assertDoesNotExist()

        compose.onNodeWithContentDescription("Re-test Iwara").performClick()
        compose.onNodeWithText("Down for maintenance. Try again later.").assertExists()
    }

    @Test
    fun `saved keys sit behind the API key item, which opens to show their options`() {
        show(FakeCustomSitesController(listOf(site().copy(hasCredentials = true))))
        compose.onNodeWithText("Safebooru").performClick()
        compose.onNode(hasText("API key") and hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Remove saved keys").assertDoesNotExist()

        compose.onNode(hasText("API key") and hasClickAction()).performScrollTo().performClick()

        compose.onNode(hasText("API key") and hasSetTextAction()).assertExists()
        compose.onNodeWithText("Remove saved keys").assertExists()
    }

    @Test
    fun `Test all reports on the status line and offers verification on a challenged row`() {
        val iwara = BuiltInSiteSummary(SourceKey.IWARA, "Iwara", "www.iwara.tv", working = false, needsVerification = false)
        val controller = FakeCustomSitesController().apply {
            builtInSites.value = listOf(iwara)
            onTestBuiltIn = { BuiltInTestResult.NEEDS_BROWSER_CHECK }
        }
        show(controller)

        compose.onNodeWithText("Test all").performClick()

        compose.onNodeWithText("0 of 1 working").assertExists()
        compose.onNodeWithText("Needs browser verification.").assertExists()
        compose.onNodeWithText("Verify in browser").assertExists()
    }

    @Test
    fun `a built-in source opens its own page with the full path, browser check and account`() {
        val iwara = BuiltInSiteSummary(SourceKey.IWARA, "Iwara", "www.iwara.tv", working = false, needsVerification = true)
        val controller = FakeCustomSitesController().apply { builtInSites.value = listOf(iwara) }
        show(controller, accountControls = { Text("Account for ${it.id}") })
        compose.onNodeWithText("Settings / Sites & accounts").assertExists()
        compose.onNodeWithText("www.iwara.tv · Needs browser verification").assertExists()

        compose.onNodeWithText("Iwara").performClick()

        compose.onNodeWithText("Settings / Sites & accounts / Iwara").assertExists()
        compose.onNodeWithText("Verify in browser").assertExists()
        compose.onNodeWithText("Account for IWARA").assertExists()
    }
}
