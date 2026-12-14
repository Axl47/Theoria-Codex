package com.theoriacodex.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.RemoveFromQueue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import com.theoriacodex.domain.model.Post

@Composable
internal fun PostQueueRows(
    post: Post,
    actions: PostMenuActions,
    onShowUpNext: () -> Unit,
    dismissThen: (() -> Unit) -> Unit,
) {
    val queue = actions.queue ?: return
    val position = queue.positionOf(post.id)
    val total = queue.posts.value.size
    if (position != null) {
        ActionMenuRow(
            Icons.AutoMirrored.Filled.QueueMusic,
            "Up next",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActionMenuDetailText("$position of $total")
                    IconButton(onClick = {
                        dismissThen { queue.removeAndAnnounce(post.id) }
                    }) {
                        Icon(Icons.Default.RemoveFromQueue, "Remove from queue")
                    }
                }
            },
            onClick = onShowUpNext,
        )
    }
    val rows = actions.queueFor(post)
    rows.forEachIndexed { index, action ->
        val openUpNext: (@Composable () -> Unit)? = if (position == null && total > 0 && index == rows.lastIndex) {
            { TextButton(onClick = onShowUpNext) { Text("Up next · $total") } }
        } else {
            null
        }
        ActionMenuRow(action.icon, action.label, trailing = openUpNext) { dismissThen(action.run) }
    }
}
