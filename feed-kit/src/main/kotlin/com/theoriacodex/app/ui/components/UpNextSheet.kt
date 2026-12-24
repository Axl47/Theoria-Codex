package com.theoriacodex.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.SourceIcon
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

fun upNextRowTestTag(id: PostId): String = "Up next:${id.source}:${id.sourcePostId}"

private class Removal(val id: PostId, val undo: () -> Unit)

@Composable
fun UpNextSheet(queue: PostQueueActions, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val posts = queue.posts.value
    var removal by remember { mutableStateOf<Removal?>(null) }
    ExpandedBottomSheet(onDismiss, modifier) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            SheetHeader("Up next", "Close Up next", onDismiss)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (posts.isEmpty()) item {
                    Text(
                        "Nothing queued",
                        Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                itemsIndexed(posts, key = { _, post -> upNextRowTestTag(post.id) }) { index, post ->
                    UpNextRow(queue, post, index + 1, posts.size) {
                        removal = queue.remove(post.id)?.let { Removal(post.id, it) }
                    }
                }
            }
            removal?.takeIf { removed -> posts.none { it.id == removed.id } }?.let { removed ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Removed from queue", Modifier.weight(1f))
                    TextButton(onClick = {
                        removal = null
                        removed.undo()
                    }) { Text("Undo") }
                }
            }
        }
    }
}

@Composable
private fun UpNextRow(queue: PostQueueActions, post: Post, position: Int, total: Int, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag(upNextRowTestTag(post.id)).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PostThumbnail(
            post,
            Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Column(Modifier.weight(1f)) {
            Text(post.menuTitle, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                SourceIcon(post.id.source)
                ActionMenuDetailText("$position of $total", singleLine = true)
            }
        }
        Row {
            IconButton(onClick = { queue.playNext(post) }, enabled = position > 1) {
                Icon(Icons.Default.VerticalAlignTop, "Move $position of $total to front")
            }
            IconButton(onClick = { queue.add(post) }, enabled = position < total) {
                Icon(Icons.Default.VerticalAlignBottom, "Move $position of $total to end")
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Default.Close, "Remove $position of $total")
            }
        }
    }
}
