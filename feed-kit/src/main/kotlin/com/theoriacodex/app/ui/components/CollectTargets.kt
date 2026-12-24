package com.theoriacodex.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.codex.CodexCoverCandidate
import com.theoriacodex.app.codex.CodexCoverImage
import com.theoriacodex.app.ui.motion.TheoriaHaptics
import com.theoriacodex.app.ui.theme.TextOverMediaShadow
import kotlin.math.ceil
import kotlin.math.roundToInt

sealed interface CollectTargetVisual {
    data object Busy : CollectTargetVisual
    data class Icon(val icon: ImageVector) : CollectTargetVisual
    data class Cover(val candidates: List<CodexCoverCandidate>, val fallback: ImageVector) : CollectTargetVisual
}

@Immutable
data class CollectTarget<out T>(val key: String, val label: String, val visual: CollectTargetVisual, val payload: T)

sealed interface CollectTargetsLayout {
    data class EdgeColumn(val atEnd: Boolean = true) : CollectTargetsLayout

    data class EdgeRow(val atTop: Boolean) : CollectTargetsLayout

    data class Rising(val anchor: Offset) : CollectTargetsLayout
}

@Stable
class CollectTargetsState<T> {
    private val bounds = mutableStateMapOf<String, Rect>()

    var armed: CollectTarget<T>? by mutableStateOf(null)
        internal set

    fun targetAt(targets: List<CollectTarget<T>>, pointer: Offset, slop: Float = 0f): CollectTarget<T>? =
        targets.firstOrNull { target -> bounds[target.key]?.inflate(slop)?.contains(pointer) == true }

    internal fun place(key: String, rect: Rect) {
        bounds[key] = rect
    }
}

@Immutable
data class ArmedColors(val container: Color, val content: Color)

@Composable
fun armedColors(armed: Boolean): ArmedColors {
    val colors = MaterialTheme.colorScheme
    return if (armed) ArmedColors(colors.primaryContainer, colors.onPrimaryContainer) else ArmedColors(colors.surfaceContainerHigh, colors.onSurface)
}

@Composable
fun <T> rememberCollectTargetsState(): CollectTargetsState<T> = remember { CollectTargetsState() }

@Composable
fun <T> CollectTargets(
    targets: List<CollectTarget<T>>,
    pointer: () -> Offset?,
    layout: CollectTargetsLayout,
    modifier: Modifier = Modifier,
    state: CollectTargetsState<T> = rememberCollectTargetsState(),
    pick: (hovered: CollectTarget<T>?) -> CollectTarget<T>? = { it },
) {
    val slop = with(LocalDensity.current) { HIT_SLOP.toPx() }
    val armed by remember(targets, pointer, state, slop, pick) {
        derivedStateOf { pick(pointer()?.let { state.targetAt(targets, it, slop) }) }
    }
    SideEffect { state.armed = armed }
    DisposableEffect(state) { onDispose { state.armed = null } }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(armed?.key) { if (armed != null) haptics.performHapticFeedback(TheoriaHaptics.Threshold) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        when (layout) {
            is CollectTargetsLayout.EdgeColumn -> {
                val fromEdge = targets.inColumns(maxHeight, targetHeight())
                val (edge, columns) = if (layout.atEnd) Alignment.CenterEnd to fromEdge.asReversed() else Alignment.CenterStart to fromEdge
                CollectTargetColumns(columns, armed?.key, state, Modifier.align(edge).padding(horizontal = 12.dp))
            }
            is CollectTargetsLayout.EdgeRow -> {
                val labelWidth = minOf(LABEL_WIDTH, (maxWidth - TARGET_GAP * (targets.size - 1)) / targets.size.coerceAtLeast(1))
                Row(
                    Modifier.align(if (layout.atTop) Alignment.TopCenter else Alignment.BottomCenter).padding(vertical = 12.dp),
                    Arrangement.spacedBy(TARGET_GAP),
                    Alignment.Top,
                ) {
                    targets.forEach { target -> CollectTargetBubble(target, target.key == armed?.key, state, labelWidth) }
                }
            }
            is CollectTargetsLayout.Rising -> {
                val anchor = layout.anchor - origin
                val top = WindowInsets.safeDrawing.getTop(LocalDensity.current)
                val room = with(LocalDensity.current) { (anchor.y - top).toDp() } - RISING_GAP
                val fromAnchor = targets.inColumns(room, targetHeight()).map { it.asReversed() }
                CollectTargetColumns(fromAnchor.asReversed(), armed?.key, state, Modifier.risingFrom(anchor), Alignment.Bottom, Modifier.width(LABEL_WIDTH))
            }
        }
    }
}

@Composable
private fun <T> CollectTargetColumns(
    columns: List<List<CollectTarget<T>>>,
    armedKey: String?,
    state: CollectTargetsState<T>,
    modifier: Modifier = Modifier,
    alignment: Alignment.Vertical = Alignment.CenterVertically,
    columnModifier: Modifier = Modifier,
) {
    Row(modifier, Arrangement.spacedBy(TARGET_GAP), alignment) {
        columns.forEach { column ->
            Column(columnModifier, Arrangement.spacedBy(TARGET_GAP), Alignment.CenterHorizontally) {
                column.forEach { target -> CollectTargetBubble(target, target.key == armedKey, state) }
            }
        }
    }
}

@Composable
private fun targetHeight(): Dp = TARGET_SIZE + LABEL_GAP + with(LocalDensity.current) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }

private fun <T> List<T>.inColumns(room: Dp, targetHeight: Dp): List<List<T>> {
    if (isEmpty()) return emptyList()
    val fitting = ((room + TARGET_GAP) / (targetHeight + TARGET_GAP)).toInt().coerceAtLeast(1)
    val columns = ceil(size / fitting.toFloat()).toInt()
    return chunked(ceil(size / columns.toFloat()).toInt())
}

private fun Modifier.risingFrom(anchor: Offset): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(constraints.maxWidth, constraints.maxHeight) {
        val fromEnd = LABEL_WIDTH.toPx() / 2f
        val nearestColumn = if (layoutDirection == LayoutDirection.Rtl) fromEnd else placeable.width - fromEnd
        placeable.place((anchor.x - nearestColumn).roundToInt(), (anchor.y - placeable.height - RISING_GAP.roundToPx()).roundToInt())
    }
}

@Composable
private fun <T> CollectTargetBubble(
    target: CollectTarget<T>,
    armed: Boolean,
    state: CollectTargetsState<T>,
    labelWidth: Dp = LABEL_WIDTH,
) {
    val scale by animateFloatAsState(if (armed) ARMED_SCALE else 1f, label = "collect-target-scale")
    val fill = armedColors(armed)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            shape = CircleShape,
            color = fill.container,
            contentColor = fill.content,
            shadowElevation = 6.dp,
            modifier = Modifier
                .size(TARGET_SIZE)
                .testTag("Collect target ${target.key}")
                .onGloballyPositioned { state.place(target.key, it.boundsInWindow()) }
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .then(if (armed) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
        ) {
            Box(Modifier.padding(if (armed) ARMED_INSET else 0.dp), contentAlignment = Alignment.Center) {
                when (val visual = target.visual) {
                    CollectTargetVisual.Busy -> CircularProgressIndicator(Modifier.size(TARGET_SIZE / 2), strokeWidth = 3.dp)
                    is CollectTargetVisual.Icon -> Icon(visual.icon, contentDescription = null)
                    is CollectTargetVisual.Cover -> CodexCoverImage(visual.candidates, null, Modifier.fillMaxSize().clip(CircleShape)) {
                        Icon(visual.fallback, contentDescription = null)
                    }
                }
            }
        }
        Text(
            target.label,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall.copy(shadow = TextOverMediaShadow),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = labelWidth).padding(top = LABEL_GAP),
        )
    }
}

private val TARGET_SIZE = 56.dp
private val LABEL_WIDTH = TARGET_SIZE + 16.dp
private val TARGET_GAP = 12.dp
private val LABEL_GAP = 4.dp
private val HIT_SLOP = 12.dp
private val ARMED_INSET = 6.dp
private val RISING_GAP = 12.dp
private const val ARMED_SCALE = 1.2f
