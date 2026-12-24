package com.theoriacodex.app.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.components.TrailChip
import com.theoriacodex.app.ui.components.TrailChipGap
import com.theoriacodex.app.ui.components.UpNextSheet
import com.theoriacodex.app.viewer.state.ViewerPanel

internal const val VIEWER_UP_NEXT_TAG = "viewer-up-next"

private class LastQueued(var count: Int)

@Composable
internal fun RowScope.ViewerUpNextChip(queued: Int, onOpen: () -> Unit) {
    if (LocalPostMenuActions.current.queue == null) return
    val last = remember { LastQueued(queued) }
    if (queued > 0) last.count = queued
    AnimatedVisibility(visible = queued > 0) {
        TrailChip(
            "Up next · ${last.count}",
            Icons.AutoMirrored.Filled.QueueMusic,
            container = ViewerVeil.Capsule,
            content = Color.White,
            onClickLabel = "Open the queue",
            onClick = onOpen,
            modifier = Modifier.padding(end = TrailChipGap).testTag(VIEWER_UP_NEXT_TAG).semantics { contentDescription = "Up next, ${last.count} queued" },
        )
    }
}

@Composable
internal fun ViewerUpNextSheet(controls: ViewerControls) {
    val queue = LocalPostMenuActions.current.queue ?: return
    UpNextSheet(queue, onDismiss = { controls.setPanelOpen(ViewerPanel.UP_NEXT, false) }, Modifier.feedsViewerActivity())
}
