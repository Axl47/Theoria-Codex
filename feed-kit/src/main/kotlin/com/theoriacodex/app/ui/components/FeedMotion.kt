package com.theoriacodex.app.ui.components

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.collectLatest

@Stable
internal class FeedMotion(private val parent: FeedMotion?, private val local: () -> Boolean) {
    val moving: Boolean
        get() = local() || parent?.moving == true
}

internal val LocalFeedMotion = staticCompositionLocalOf<FeedMotion?> { null }

@Composable
fun ProvideFeedMotion(scrollable: ScrollableState, content: @Composable () -> Unit) {
    var rested by remember(scrollable) { mutableStateOf(!scrollable.isScrollInProgress) }
    LaunchedEffect(scrollable) {
        snapshotFlow { scrollable.isScrollInProgress }.collectLatest { scrolling ->
            if (scrolling) {
                rested = false
            } else if (!rested) {
                repeat(REST_FRAMES) { withFrameNanos { } }
                rested = true
            }
        }
    }
    ProvideFeedMotion(scrollable, { scrollable.isScrollInProgress || !rested }, content)
}

@Composable
internal fun ProvideFeedMotion(key: Any, moving: () -> Boolean, content: @Composable () -> Unit) {
    val parent = LocalFeedMotion.current
    val motion = remember(parent, key) { FeedMotion(parent, moving) }
    CompositionLocalProvider(LocalFeedMotion provides motion, content = content)
}

private const val REST_FRAMES = 2
