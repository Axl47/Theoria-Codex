package com.theoriacodex.app.viewer

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.tags.TagActionMenu
import com.theoriacodex.app.tags.TagChipAction
import com.theoriacodex.app.tags.rememberSavedTagAction
import com.theoriacodex.app.ui.components.ActionMenuSheet

@Composable
internal fun ViewerTrailPath(
    trail: ViewerTrail,
    source: String,
    indexLabel: String?,
    forks: ViewerTrailForks,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Column(
        modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(role = Role.Button, onClickLabel = "Show trail") { onInteraction(); open = true }
            .padding(horizontal = 4.dp)
            .testTag(VIEWER_TRAIL_PATH_TAG),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                trail.crumbs.takeLast(2).joinToString(" › ") { it.label },
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        Text(
            listOfNotNull(source, indexLabel).joinToString("  "),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = ViewerVeil.SECONDARY_TEXT_ALPHA),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (open) {
        HoldChrome(forks)
        ViewerTrailSheet(trail, forks, onDismiss = { open = false }) { move ->
            open = false
            onInteraction()
            move()
        }
    }
}

@Composable
private fun ViewerTrailSheet(trail: ViewerTrail, forks: ViewerTrailForks, onDismiss: () -> Unit, onMove: (() -> Unit) -> Unit) {
    ActionMenuSheet(onDismiss, Modifier.feedsViewerActivity()) {
        Text(
            "Trail",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        trail.crumbs.forEachIndexed { index, crumb ->
            ViewerTrailStep(
                crumb,
                index,
                current = index == trail.crumbs.lastIndex,
                remove = { onMove { trail.onRemove(index) } }.takeIf { trail.crumbs.removal(index) != null },
                forks = forks,
                onClick = { if (index == trail.crumbs.lastIndex) onDismiss() else onMove { trail.onCrumb(index) } },
            )
        }
    }
}

@Composable
private fun ViewerTrailStep(
    crumb: ViewerCrumb,
    index: Int,
    current: Boolean,
    remove: (() -> Unit)?,
    forks: ViewerTrailForks,
    onClick: () -> Unit,
) {
    val save = crumb.tag?.let { rememberSavedTagAction(it.source, it.value) }
    val actions = listOfNotNull(remove?.let { TagChipAction("Remove from trail", it) }, save)
    var menuOpen by remember { mutableStateOf(false) }
    if (menuOpen) HoldChrome(forks)
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = if (current) null else "Back to ${crumb.label}",
                    onLongClickLabel = "Manage ${crumb.label}".takeIf { actions.isNotEmpty() },
                    onLongClick = { menuOpen = true }.takeIf { actions.isNotEmpty() },
                    onClick = onClick,
                )
                .semantics { if (current) selected = true }
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("viewer-trail-crumb-$index"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                crumb.label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TagActionMenu(menuOpen, actions, Modifier.feedsViewerActivity()) { menuOpen = false }
    }
}

internal const val VIEWER_TRAIL_PATH_TAG = "viewer-trail-path"
