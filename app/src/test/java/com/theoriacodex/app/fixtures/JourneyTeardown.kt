package com.theoriacodex.app.fixtures

import androidx.compose.ui.test.junit4.ComposeTestRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

internal fun ComposeTestRule.tearDownJourney(graph: JourneyAppContainer, scope: CoroutineScope, hideApp: () -> Unit) {
    mainClock.autoAdvance = true
    runOnIdle(hideApp)
    waitForIdle()
    runBlocking(Dispatchers.IO) { graph.shutdown() }
    scope.cancel()
}
