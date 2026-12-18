package com.theoriacodex.app.codex

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.media.DurationFilterMetadata
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.components.InlineNameField
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Post

class CodexHeaderActions(
    val onRename: ((String) -> Unit)?,
    val onOpenActions: ((State<List<Post>>) -> Unit)?,
    val onTopUpOffline: (() -> Unit)?,
)

@Composable
internal fun CodexEditableHeader(
    codexId: String,
    codexName: String,
    posts: List<Post>,
    visiblePosts: List<Post>,
    filtersActive: Boolean,
    editSelection: CodexEditSelection,
    headerActions: CodexHeaderActions,
    onEditSelectionChange: (CodexEditSelection) -> Unit,
    onBack: () -> Unit,
    onAddPostsToAnotherCodex: (List<Post>) -> Unit,
    onRemovePosts: ((List<Post>) -> Unit)?,
    readFailed: Boolean = false,
) {
    val selected = { posts.filter { it.id in editSelection.selectedPostIds } }
    val shown = rememberUpdatedState(visiblePosts)
    CodexTitleBar(
        codexName = codexName,
        summary = codexItemSummary(
            visibleCount = visiblePosts.size,
            totalCount = posts.size,
            filtersActive = filtersActive,
            selectedCount = editSelection.selectedPostIds.size.takeIf { editSelection.active },
        ).takeUnless { readFailed },
        onRename = headerActions.onRename.takeUnless { editSelection.active || codexId.startsWith(ProfileLibraryIds.LIKES_PREFIX) },
        onBack = onBack,
    ) {
        if (editSelection.active) {
            CodexSelectionActions(
                editSelection,
                onCancel = { onEditSelectionChange(editSelection.exit()) },
                onAdd = { selected().also { onEditSelectionChange(editSelection.exit()) }.let(onAddPostsToAnotherCodex) },
                onRemove = onRemovePosts?.let { remove -> { selected().also { onEditSelectionChange(editSelection.exit()) }.let(remove) } },
            )
        } else {
            CodexOfflineRingFor(codexId, headerActions.onTopUpOffline)
            IconButton(enabled = posts.isNotEmpty(), onClick = { onEditSelectionChange(editSelection.begin()) }) {
                Icon(Icons.Default.Checklist, contentDescription = "Select posts")
            }
            headerActions.onOpenActions?.let { open ->
                IconButton(onClick = { open(shown) }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
            }
        }
    }
}

@Composable
private fun CodexTitleBar(
    codexName: String,
    summary: String?,
    onRename: ((String) -> Unit)?,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        if (renaming && onRename != null) {
            InlineNameField(
                codexName, MaterialTheme.typography.titleMedium,
                Modifier.weight(1f).padding(end = 8.dp).testTag("codex-name-field"),
            ) { name ->
                renaming = false
                name?.let(onRename)
            }
        } else {
            CodexTitle(codexName, summary, Modifier.weight(1f), onRename?.let { { renaming = true } })
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                content = actions,
            )
        }
    }
}

@Composable
private fun CodexTitle(codexName: String, summary: String?, modifier: Modifier, onRename: (() -> Unit)?) {
    Column(
        modifier = modifier.then(
            if (onRename != null) Modifier.clickable(onClickLabel = "Rename", onClick = onRename) else Modifier,
        ),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(codexName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (summary != null) {
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CodexSelectionActions(
    editSelection: CodexEditSelection,
    onCancel: () -> Unit,
    onAdd: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val selectedCount = editSelection.selectedPostIds.size
    TextButton(onClick = onCancel) { Text("Cancel") }
    IconButton(enabled = selectedCount > 0, onClick = onAdd) {
        Icon(
            Icons.Default.BookmarkAdd,
            contentDescription = codexSelectedPostActionDescription("Add", selectedCount, "to another Codex"),
        )
    }
    onRemove?.let { remove ->
        IconButton(enabled = selectedCount > 0, onClick = remove) {
            Icon(
                Icons.Default.Delete,
                contentDescription = codexSelectedPostActionDescription("Remove", selectedCount, "from this Codex"),
            )
        }
    }
}

internal val FeedView.countPending: Boolean
    get() = durations === DurationFilterMetadata.RESOLVING && visiblePosts.isEmpty()

internal fun codexItemSummary(
    visibleCount: Int,
    totalCount: Int,
    filtersActive: Boolean,
    selectedCount: Int? = null,
): String {
    if (selectedCount != null) return "$selectedCount/$totalCount"
    return if (filtersActive) "$visibleCount of $totalCount posts" else codexPostCount(totalCount)
}

fun codexPostCount(count: Int): String = "$count ${countNoun(count, "post")}"

internal fun codexSelectedPostActionDescription(
    action: String,
    selectedCount: Int,
    destination: String,
): String {
    val postLabel = if (selectedCount == 1) "post" else "posts"
    return "$action $selectedCount selected $postLabel $destination"
}
