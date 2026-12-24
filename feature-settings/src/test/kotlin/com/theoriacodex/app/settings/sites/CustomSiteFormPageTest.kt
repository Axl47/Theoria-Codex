package com.theoriacodex.app.settings.sites

import com.theoriacodex.app.ui.undo.DEFAULT_UNDO_DURATION
import androidx.lifecycle.ViewModelStore
import com.theoriacodex.app.customsites.CustomSiteMutation
import com.theoriacodex.app.customsites.SitesRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CustomSiteFormPageTest {
    private val controller = FakeCustomSitesController()

    private fun TestScope.owner() =
        CustomSitesViewModel(controller, siteChecks(controller, backgroundScope), backgroundScope).also { runCurrent() }

    @Test fun `a removed site can still be restored after another site's form opened and closed`() = runTest {
        controller.sites.value = listOf(site(), site("custom_other_example", "Other", "other.example"))
        val owner = owner()
        owner.onAction(CustomSitesAction.Remove("custom_safebooru_org"))
        owner.onAction(CustomSitesAction.StartEdit("custom_other_example"))
        owner.formPageShown("form")
        owner.formPageGone("form")
        owner.onAction(CustomSitesAction.ActOnRemoval("custom_safebooru_org"))
        advanceTimeBy(DEFAULT_UNDO_DURATION.inWholeMilliseconds + 1)
        assertEquals(listOf("Safebooru", "Other"), owner.state.value.shownSites.map { it.label })
        assertEquals(emptyList<String>(), controller.removals)
    }

    @Test fun `opening a form asks for its page, and only that page closing drops it`() = runTest {
        val owner = owner()
        owner.onAction(CustomSitesAction.StartAdd)
        owner.formOpenings.first()
        owner.formPageShown("first")
        owner.onAction(CustomSitesAction.StartAdd)
        owner.formPageGone("first")
        assertNotNull("A page closing before the new form has its own", owner.state.value.form)
        owner.formPageShown("second")
        owner.formPageGone("first")
        assertNotNull(owner.state.value.form)
        owner.formPageGone("second")
        assertNull(owner.state.value.form)
    }

    @Test fun `a save that finishes after its form closed leaves the site's next form alone`() = runTest {
        controller.sites.value = listOf(site())
        val saved = CompletableDeferred<CustomSiteMutation>()
        controller.onUpdate = { _, _ -> saved.await() }
        val owner = owner()
        owner.onAction(CustomSitesAction.StartEdit("custom_safebooru_org"))
        owner.onAction(CustomSitesAction.SetClearCredentials(true))
        owner.onAction(CustomSitesAction.SaveEdit)
        runCurrent()
        owner.onAction(CustomSitesAction.CloseForm)
        owner.onAction(CustomSitesAction.StartEdit("custom_safebooru_org"))
        saved.complete(CustomSiteMutation.Success)
        runCurrent()
        assertNotNull(owner.state.value.form)
    }

    @Test fun `a shared site still waiting for a save goes with the visit it reached, a newer one stays (ADR 0243)`() = runTest {
        controller.onProbe = { supported() }
        controller.onAdd = { CompletableDeferred<CustomSiteMutation>().await() }
        fun leaveWhileSaving(meanwhile: () -> Unit) {
            val visit = ViewModelStore()
            val owner = owner().also { visit.put("sites", it) }
            backgroundScope.launch { owner.acceptSetupRequests() }
            owner.onAction(CustomSitesAction.StartAdd)
            owner.onAction(CustomSitesAction.SetAddress("safebooru.org"))
            owner.onAction(CustomSitesAction.Probe)
            runCurrent()
            owner.onAction(CustomSitesAction.SaveNew)
            runCurrent()
            controller.requestSetup("https://other.example", probe = false)
            runCurrent()
            meanwhile()
            visit.clear()
        }
        leaveWhileSaving {}
        assertNull(controller.setupRequest.value)
        leaveWhileSaving { controller.requestSetup("https://latest.example", probe = false) }
        assertEquals("https://latest.example", (controller.setupRequest.value as SitesRequest.Add).address)
    }
}
