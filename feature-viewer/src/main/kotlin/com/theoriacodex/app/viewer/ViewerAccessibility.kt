package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalAccessibilityManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun ViewerChromeAutoHideEffect(
    chromeVisible: Boolean,
    activity: () -> Int,
    interactionBlocked: Boolean,
    touchExplorationEnabled: Boolean,
    onHide: () -> Unit,
) {
    val accessibility = LocalAccessibilityManager.current
    val timeoutMillis = accessibility?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = VIEWER_CHROME_TIMEOUT_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
    ) ?: VIEWER_CHROME_TIMEOUT_MS
    val currentActivity by rememberUpdatedState(activity)
    val currentOnHide by rememberUpdatedState(onHide)
    LaunchedEffect(chromeVisible, interactionBlocked, touchExplorationEnabled, timeoutMillis) {
        if (chromeVisible && !interactionBlocked && !touchExplorationEnabled) {
            snapshotFlow { currentActivity() }.collectLatest {
                delay(timeoutMillis)
                currentOnHide()
            }
        }
    }
}

private const val VIEWER_CHROME_TIMEOUT_MS = 5_000L
