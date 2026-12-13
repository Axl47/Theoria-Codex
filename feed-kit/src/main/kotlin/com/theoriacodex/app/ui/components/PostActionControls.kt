package com.theoriacodex.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.codex.LocalCodexPostIds
import com.theoriacodex.app.codex.codexSavedColor
import com.theoriacodex.app.creator.CreatorProfileAction
import com.theoriacodex.app.ui.motion.LikedHeartColor
import com.theoriacodex.domain.model.Post

const val SAVE_TO_CODEX_LABEL = "Save to Codex"

@Composable
fun PostShortcutBar(
    post: Post,
    liked: Boolean,
    onToggleLike: () -> Unit,
    onSaveToCodex: () -> Unit,
    onDownload: () -> Unit,
    onShare: (() -> Unit)?,
    saveLabel: String = SAVE_TO_CODEX_LABEL,
    canDownload: Boolean = true,
    hideUnavailableShare: Boolean = false,
) {
    val inCodex = post.id in LocalCodexPostIds.current.value
    PostShortcutSurface {
        if (liked) {
            PostShortcut(Icons.Default.Favorite, "Liked", "Unlike post", tint = LikedHeartColor, onClick = onToggleLike)
        } else {
            PostShortcut(Icons.Outlined.FavoriteBorder, "Like", "Like post", onClick = onToggleLike)
        }
        if (inCodex) {
            val label = if (saveLabel == SAVE_TO_CODEX_LABEL) "In a Codex" else saveLabel
            PostShortcut(
                Icons.Default.BookmarkAdded, label, "In a Codex. $saveLabel",
                tint = codexSavedColor(), onClick = onSaveToCodex,
            )
        } else {
            PostShortcut(Icons.Default.BookmarkAdd, saveLabel, saveLabel, onClick = onSaveToCodex)
        }
        PostShortcut(Icons.Default.Download, "Download", "Save to device", enabled = canDownload, onClick = onDownload)
        if (onShare != null || !hideUnavailableShare) {
            PostShortcut(Icons.Default.Share, "Share", "Share", enabled = onShare != null) { onShare?.invoke() }
        }
    }
}

@Composable
fun PostShortcutSurface(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Layout(content, Modifier.padding(4.dp)) { shortcuts, constraints ->
            val widestWord = shortcuts.maxOf { it.minIntrinsicWidth(Constraints.Infinity) }
            val columns = listOf(shortcuts.size, 2).firstOrNull { it * widestWord <= constraints.maxWidth } ?: 1
            val cell = constraints.maxWidth / columns
            val rows = shortcuts.map { it.measure(Constraints(minWidth = cell, maxWidth = cell)) }.chunked(columns)
            val rowHeights = rows.map { row -> row.maxOf { it.height } }
            layout(constraints.maxWidth, rowHeights.sum()) {
                var y = 0
                rows.forEachIndexed { rowIndex, row ->
                    row.forEachIndexed { column, shortcut -> shortcut.placeRelative(column * cell, y) }
                    y += rowHeights[rowIndex]
                }
            }
        }
    }
}

@Composable
fun PostShortcut(
    icon: ImageVector,
    label: String,
    description: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.38f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, null, tint = tint)
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}

fun postOverflowActions(
    post: Post,
    menuActions: PostMenuActions,
    creators: List<CreatorProfileAction>,
    openCreator: (CreatorProfileAction) -> Unit,
    onStartOver: (() -> Unit)?,
    onGoToSearch: (() -> Unit)?,
): List<PostMenuAction> = buildList {
    creators.drop(1).forEach { creator ->
        add(PostMenuAction(creator.label, Icons.Default.Person) { openCreator(creator) })
    }
    onStartOver?.let { add(PostMenuAction("Start over", Icons.Default.Replay, it)) }
    onGoToSearch?.let { add(PostMenuAction("Go to Search", Icons.Default.Search, it)) }
    addAll(menuActions.availableFor(post))
}

@Composable
fun PostOverflowButton(
    actions: List<PostMenuAction>,
    select: (() -> Unit) -> Unit,
    removeLabel: String = "Remove from Codex",
    onRemove: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    fun choose(action: () -> Unit) {
        expanded = false
        select(action)
    }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "More post actions") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    leadingIcon = { Icon(action.icon, null) },
                    onClick = { choose(action.run) },
                )
            }
            onRemove?.let { remove ->
                HorizontalDivider()
                val error = MaterialTheme.colorScheme.error
                DropdownMenuItem(
                    text = { Text(removeLabel, color = error) },
                    leadingIcon = { Icon(Icons.Default.Delete, null, tint = error) },
                    onClick = { choose(remove) },
                )
            }
        }
    }
}
