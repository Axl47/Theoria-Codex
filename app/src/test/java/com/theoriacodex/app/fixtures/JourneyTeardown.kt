package com.theoriacodex.app.fixtures

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.IdlingResource
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

internal fun ComposeContentTestRule.showJourney(content: @Composable () -> Unit): () -> Unit {
    val shown = mutableStateOf(true)
    var owner: ViewModelStoreOwner? = null
    setContent {
        val current = LocalViewModelStoreOwner.current
        SideEffect { owner = current }
        if (shown.value) content()
    }
    return { shown.value = false; owner?.viewModelStore?.clear() }
}

internal fun ComposeTestRule.tearDownJourney(graph: JourneyAppContainer, scope: CoroutineScope, hideApp: () -> Unit) {
    mainClock.autoAdvance = true
    runOnIdle(hideApp)
    waitForIdle(graph)
    runBlocking(Dispatchers.IO) { graph.shutdown() }
    scope.cancel()
}

internal fun ComposeTestRule.waitForIdle(graph: JourneyAppContainer) {
    val stores = object : IdlingResource {
        override val isIdleNow: Boolean get() = graph.storesIdle
    }
    registerIdlingResource(stores)
    try {
        waitForIdle()
    } finally {
        unregisterIdlingResource(stores)
    }
}
