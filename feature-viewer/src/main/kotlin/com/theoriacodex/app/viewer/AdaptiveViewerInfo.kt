package com.theoriacodex.app.viewer

import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.components.TheoriaDialog
import com.theoriacodex.app.ui.components.windowIsSidewaysPhone
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.theoriacodex.app.ui.useViewerInfoSidePanel

internal val VIEWER_INFO_PANEL_WIDTH = 400.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdaptiveViewerInfo(onDismiss: () -> Unit, content: @Composable (close: (@Composable () -> Unit)?) -> Unit) {
    val widthDp = LocalWindowInfo.current.containerSize.width / LocalDensity.current.density
    val besidePicture = windowIsSidewaysPhone()
    if (besidePicture || useViewerInfoSidePanel(widthDp)) {
        ViewerInfoSidePanel(onDismiss, dimmed = !besidePicture) {
            if (besidePicture) {
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End)).padding(top = 8.dp)) {
                    content { IconButton(onDismiss) { Icon(Icons.Default.Close, "Close info") } }
                }
            } else {
                Column(modifier = Modifier.padding(16.dp)) {
                    TextButton(onClick = onDismiss) { Text("Close info") }
                    Box(modifier = Modifier.weight(1f)) { content(null) }
                }
            }
        }
    } else {
        ExpandedBottomSheet(onDismiss, Modifier.feedsViewerActivity()) { content(null) }
    }
}

@Composable
private fun ViewerInfoSidePanel(onDismiss: () -> Unit, dimmed: Boolean, content: @Composable () -> Unit) {
    TheoriaDialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = dimmed)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        if (!dimmed) SideEffect { window?.setDimAmount(0f) }
        Row(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxHeight().clickable(null, null, onClick = onDismiss))
            Surface(modifier = Modifier.feedsViewerActivity().width(VIEWER_INFO_PANEL_WIDTH).fillMaxHeight(), content = content)
        }
    }
}
