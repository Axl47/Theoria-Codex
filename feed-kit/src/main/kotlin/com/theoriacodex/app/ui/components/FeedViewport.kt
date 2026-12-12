package com.theoriacodex.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.theoriacodex.app.search.LocalPostWatchPresentation
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutBoundsHolder
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layoutBounds
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.UnplacedAwareModifierNode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

@Stable
internal class FeedViewport(val bounds: LayoutBoundsHolder, val playbackReady: State<Boolean>)

internal val LocalFeedViewport = staticCompositionLocalOf<FeedViewport?> { null }

@Composable
internal fun rememberFeedViewport(scrollReady: Boolean = true): FeedViewport {
    val ready = rememberFeedPlaybackReady(scrollReady)
    return remember(ready) { FeedViewport(LayoutBoundsHolder(), ready) }
}

@Composable
internal fun rememberFeedPlaybackReady(scrollReady: Boolean = true): State<Boolean> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val watch = LocalPostWatchPresentation.current
    val restored = rememberUpdatedState(scrollReady)
    return remember(lifecycle, watch) {
        derivedStateOf { restored.value && watch.value.loaded && lifecycle.value.isAtLeast(Lifecycle.State.STARTED) }
    }
}

@Composable
fun ProvideFeedViewport(content: @Composable () -> Unit) {
    val viewport = rememberFeedViewport()
    Box(Modifier.layoutBounds(viewport.bounds), propagateMinConstraints = true) {
        CompositionLocalProvider(LocalFeedViewport provides viewport, content = content)
    }
}

internal fun Modifier.onPlacedStateChanged(onChanged: (Boolean) -> Unit): Modifier =
    this then PlacedStateElement(onChanged)

private data class PlacedStateElement(
    private val onChanged: (Boolean) -> Unit,
) : ModifierNodeElement<PlacedStateNode>() {
    override fun create(): PlacedStateNode = PlacedStateNode(onChanged)

    override fun update(node: PlacedStateNode) {
        node.onChanged = onChanged
    }
}

private class PlacedStateNode(
    var onChanged: (Boolean) -> Unit,
) : Modifier.Node(), LayoutAwareModifierNode, UnplacedAwareModifierNode {
    override fun onPlaced(coordinates: LayoutCoordinates) {
        onChanged(true)
    }

    override fun onUnplaced() {
        onChanged(false)
    }

    override fun onDetach() {
        onChanged(false)
    }

    override fun onReset() {
        onChanged(false)
    }
}
