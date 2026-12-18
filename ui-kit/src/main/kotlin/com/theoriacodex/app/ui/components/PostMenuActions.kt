package com.theoriacodex.app.ui.components

import com.theoriacodex.domain.adapter.CreatorBrowsing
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
import androidx.compose.material.icons.filled.Source
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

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
    val creatorBrowsing: State<CreatorBrowsing> = mutableStateOf(CreatorBrowsing.Empty),
    val queue: PostQueueActions? = null,
) {
    fun forScreen(toggleLike: (Post) -> Unit, saveToCodex: (Post) -> Unit) = PostMenuActions(
        openOriginalPost, openInBrowser, findOnOtherSites, share, copyTags, copyLink, openCreator, openPostCreator,
        likedPostIds, toggleLike, saveToDevice, saveToCodex, creatorBrowsing, queue,
    )
}

val LocalPostMenuActions = staticCompositionLocalOf { PostMenuActions() }

fun likedWithPending(liked: Set<PostId>, pending: Set<PostId>): Set<PostId> =
    if (pending.isEmpty()) liked else (liked - pending) + (pending - liked)

@Composable
fun ProvidePostActions(
    toggleLike: ((Post) -> Unit)? = null,
    saveToCodex: ((Post) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val app = LocalPostMenuActions.current
    val like by rememberUpdatedState(toggleLike ?: app.toggleLike)
    val save by rememberUpdatedState(saveToCodex ?: app.saveToCodex)
    val screen = remember(app) { app.forScreen({ post -> like(post) }, { post -> save(post) }) }
    CompositionLocalProvider(LocalPostMenuActions provides screen, content = content)
}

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

fun PostMenuActions.queueFor(post: Post): List<PostMenuAction> {
    val queue = queue ?: return emptyList()
    val position = queue.positionOf(post.id)
    return listOfNotNull(
        PostMenuAction("Play next", Icons.Default.QueuePlayNext) { queue.playNext(post); queue.announce("Plays next") }
            .takeIf { position != 1 },
        PostMenuAction("Add to queue", Icons.Default.AddToQueue) { queue.add(post); queue.announce("Added to queue") }
            .takeIf { position == null },
    )
}

fun formatShareText(label: String, url: String): String = "$label\n$url"

fun sharePostLink(context: Context, url: String, label: String? = null) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, label?.let { formatShareText(it, url) } ?: url)
    label?.let { send.putExtra(Intent.EXTRA_TITLE, it) }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
