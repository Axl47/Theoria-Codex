package com.theoriacodex.app.ui.components

import com.theoriacodex.domain.model.CreatorProfile
import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddToQueue
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.filled.RemoveFromQueue
import androidx.compose.material.icons.filled.Source
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey

@Immutable
class PostMenuActions(
    val openOriginalPost: (url: String) -> Unit = {},
    val openInBrowser: (url: String) -> Unit = {},
    val findOnOtherSites: (Post) -> (() -> Unit)? = { null },
    val share: (url: String) -> Unit = {},
    val copyTags: (Post) -> Unit = {},
    val copyLink: (url: String) -> Unit = {},
    val openCreator: (CreatorProfile) -> Unit = {},
    val openPostCreator: (Post) -> Unit = {},
    val likedPostIds: State<Set<PostId>> = mutableStateOf(emptySet()),
    val toggleLike: (Post) -> Unit = {},
    val saveToDevice: (Post) -> Unit = {},
    val saveToCodex: (Post) -> Unit = {},
    val creatorBrowsingSources: State<Set<SourceKey>> = mutableStateOf(emptySet()),
    val queuedPostIds: State<Set<PostId>> = mutableStateOf(emptySet()),
    val playNext: ((Post) -> Unit)? = null,
    val addToQueue: ((Post) -> Unit)? = null,
    val removeFromQueue: (Post) -> Unit = {},
)

val LocalPostMenuActions = staticCompositionLocalOf { PostMenuActions() }

class PostMenuAction(val label: String, val icon: ImageVector, val run: () -> Unit)

private val Post.link: String? get() = pageUrl?.trim()?.takeIf(String::isNotBlank)

fun PostMenuActions.shareFor(post: Post): (() -> Unit)? = post.link?.let { url -> { share(url) } }

fun PostMenuActions.availableFor(post: Post): List<PostMenuAction> = listOfNotNull(
    post.originUrl?.let { url -> PostMenuAction("Open original post", Icons.Default.Source) { openOriginalPost(url) } },
    findOnOtherSites(post)?.let { find -> PostMenuAction("Find on other sites", Icons.Default.ImageSearch, find) },
    post.link?.let { url -> PostMenuAction("Open in browser", Icons.Default.Public) { openInBrowser(url) } },
    PostMenuAction("Copy tags", Icons.Default.ContentCopy) { copyTags(post) },
    post.link?.let { url -> PostMenuAction("Copy link", Icons.Default.Link) { copyLink(url) } },
)

fun PostMenuActions.queueFor(post: Post): List<PostMenuAction> =
    if (post.id in queuedPostIds.value) {
        listOf(PostMenuAction("Remove from queue", Icons.Default.RemoveFromQueue) { removeFromQueue(post) })
    } else {
        listOfNotNull(
            playNext?.let { play -> PostMenuAction("Play next", Icons.Default.QueuePlayNext) { play(post) } },
            addToQueue?.let { add -> PostMenuAction("Add to queue", Icons.Default.AddToQueue) { add(post) } },
        )
    }

fun formatShareText(label: String, url: String): String = "$label\n$url"

fun sharePostLink(context: Context, url: String, label: String? = null) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, label?.let { formatShareText(it, url) } ?: url)
    label?.let { send.putExtra(Intent.EXTRA_TITLE, it) }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
