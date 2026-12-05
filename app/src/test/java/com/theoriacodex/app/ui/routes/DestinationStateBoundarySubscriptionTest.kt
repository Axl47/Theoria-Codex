package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DestinationStateBoundarySubscriptionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `independent boundary subscriptions recompose only their consuming child`() {
        val settingsState = mutableStateOf("settings-0")
        val recentsState = mutableStateOf("recents-0")
        var shellCompositions = 0
        val destinationCompositions = linkedMapOf("settings" to 0, "recents" to 0)
        val renderedValues = linkedMapOf<String, String>()

        setBoundaryContent(settingsState, recentsState, destinationCompositions, renderedValues) {
            shellCompositions += 1
        }
        composeRule.waitForIdle()
        val settledShellCompositions = shellCompositions
        val settledDestinationCompositions = destinationCompositions.toMap()

        composeRule.runOnIdle { settingsState.value = "settings-1" }
        composeRule.waitForIdle()
        assertDestinationsAdvanced(
            initialShell = settledShellCompositions, currentShell = shellCompositions,
            initial = settledDestinationCompositions,
            current = destinationCompositions,
            advanced = setOf("settings"),
        )
        assertEquals("settings-1", renderedValues["settings"])

        composeRule.runOnIdle { recentsState.value = "recents-1" }
        composeRule.waitForIdle()
        assertDestinationsAdvanced(
            initialShell = settledShellCompositions, currentShell = shellCompositions,
            initial = settledDestinationCompositions,
            current = destinationCompositions,
            advanced = setOf("settings", "recents"),
        )
        assertEquals("recents-1", renderedValues["recents"])
    }

    private fun assertDestinationsAdvanced(
        initialShell: Int, currentShell: Int,
        initial: Map<String, Int>,
        current: Map<String, Int>,
        advanced: Set<String>,
    ) {
        assertEquals(initialShell, currentShell)
        assertEquals(
            initial.mapValues { (name, count) -> count + if (name in advanced) 1 else 0 },
            current,
        )
    }

    private fun MutableMap<String, Int>.increment(name: String) {
        this[name] = getValue(name) + 1
    }

    private fun setBoundaryContent(
        settingsState: State<String>,
        recentsState: State<String>,
        destinationCompositions: MutableMap<String, Int>,
        renderedValues: MutableMap<String, String>,
        onShellComposition: () -> Unit,
    ) {
        composeRule.setContent {
            onShellComposition()
            DestinationStateBoundary(settingsState) { value ->
                destinationCompositions.increment("settings")
                renderedValues["settings"] = value
            }
            DestinationStateBoundary(recentsState) { value ->
                destinationCompositions.increment("recents")
                renderedValues["recents"] = value
            }
        }
    }
}
