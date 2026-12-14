package com.theoriacodex.app.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.theoriacodex.domain.model.Query

class TrailSearchActions(
    val save: (Query) -> Unit,
    val open: (Query) -> Unit,
    val isSaved: (Query) -> Boolean,
) {
    companion object {
        val None = TrailSearchActions({}, {}, { false })
    }
}

val LocalTrailSearchActions = staticCompositionLocalOf { TrailSearchActions.None }

@Composable
internal fun ViewerTrailSearchButtons(trail: ViewerTrail, onInteraction: () -> Unit) {
    val actions = LocalTrailSearchActions.current
    val query = trail.levelQuery?.takeIf { trail.crumbs.lastOrNull()?.tag != null && actions != TrailSearchActions.None } ?: return
    val saved = actions.isSaved(query)
    IconButton(
        onClick = { onInteraction(); actions.save(query) },
        enabled = !saved,
        modifier = Modifier.testTag("viewer-trail-save-search"),
    ) {
        Icon(
            if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
            contentDescription = if (saved) "Saved" else "Save search",
            tint = Color.White,
        )
    }
    IconButton(onClick = { onInteraction(); actions.open(query) }, modifier = Modifier.testTag("viewer-trail-open-search")) {
        Icon(Icons.Default.Search, contentDescription = "Open in Search", tint = Color.White)
    }
}

@Composable
internal fun ViewerTrailIconButton(icon: ImageVector, description: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(ViewerVeil.Capsule)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}
