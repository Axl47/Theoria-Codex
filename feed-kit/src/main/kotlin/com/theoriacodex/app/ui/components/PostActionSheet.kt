package com.theoriacodex.app.ui.components

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.theoriacodex.app.codex.PreloadCodexSaveRelevance
import com.theoriacodex.app.creator.CreatorProfileAction
import com.theoriacodex.app.creator.creatorProfileActions
import com.theoriacodex.app.post.displayTitleOrNull
import com.theoriacodex.app.related.LocalRelatedPostsSupport
import com.theoriacodex.app.source.SourceIcon
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.viewer.buildViewerImageRequest
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query

@Composable
fun PostActionSheet(
    post: Post,
    onDismiss: () -> Unit,
    onToggleLike: ((Post) -> Unit)? = null,
    onSaveToDevice: ((Post) -> Unit)? = null,
    onSaveToCodex: ((Post) -> Unit)? = null,
    saveToCodexQuery: Query? = null,
    saveToCodexLabel: String = SAVE_TO_CODEX_LABEL,
    onRemoveFromCodex: (() -> Unit)? = null,
    removeLabel: String = "Remove from Codex",
    onGoToSearch: (() -> Unit)? = null,
    onStartOver: (() -> Unit)? = null,
    onShowRelated: (() -> Unit)? = null,
    shownCreators: List<CreatorProfile> = emptyList(),
    onLookAlikes: (() -> Unit)? = null,
    tagContent: @Composable () -> Unit,
) {
    PreloadCodexSaveRelevance(post, saveToCodexQuery)

    var showingTerms by rememberSaveable { mutableStateOf(false) }
    if (showingTerms) {
        ExpandedBottomSheet(onDismiss) { tagContent() }
        return
    }

    val actions = LocalPostMenuActions.current
    var showingUpNext by rememberSaveable { mutableStateOf(false) }
    val queue = actions.queue
    if (showingUpNext && queue != null) {
        UpNextSheet(queue, onDismiss)
        return
    }
    fun dismissThen(action: () -> Unit) {
        onDismiss()
        action()
    }
    val creatorActions = creatorProfileActions(post, actions.creatorBrowsingSources.value)
        .filterNot { action -> shownCreators.any { it.followKey() == action.profile?.followKey() } }

    fun openCreator(action: CreatorProfileAction) =
        action.profile?.let(actions.openCreator) ?: actions.openPostCreator(post)

    val overflow = buildList {
        creatorActions.drop(1).forEach { creator ->
            add(PostMenuAction(creator.label, Icons.Default.Person) { openCreator(creator) })
        }
        onStartOver?.let { add(PostMenuAction("Start over", Icons.Default.Replay, it)) }
        onGoToSearch?.let { add(PostMenuAction("Go to Search", Icons.Default.Search, it)) }
        addAll(actions.availableFor(post))
    }

    ActionMenuSheet(onDismiss) {
        PostActionHeader(
            post,
            creator = creatorActions.firstOrNull()?.let { action ->
                HeaderLink(action.label) { dismissThen { openCreator(action) } }
            },
            trailing = { PostOverflowButton(overflow, ::dismissThen, removeLabel, onRemoveFromCodex) },
        )
        PostSheetShortcuts(
            post, actions, saveToCodexLabel,
            toggleLike = onToggleLike ?: actions.toggleLike,
            saveToCodex = onSaveToCodex ?: actions.saveToCodex,
            saveToDevice = onSaveToDevice ?: actions.saveToDevice,
            dismissThen = ::dismissThen,
        )
        PostQueueRows(post, actions, onShowUpNext = { showingUpNext = true }, ::dismissThen)
        if (actions.queue != null) ActionMenuDivider()
        ActionMenuRow(
            Icons.Default.Sell, "Search terms",
            trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.heightIn(min = 48.dp)) },
        ) { showingTerms = true }
        onShowRelated?.takeIf { LocalRelatedPostsSupport.current(post.id.source) }?.let { showRelated ->
            ActionMenuRow(Icons.Default.AutoAwesome, "More like this") { dismissThen(showRelated) }
        }
        onLookAlikes?.let { lookAlikes ->
            ActionMenuRow(Icons.Default.ImageSearch, "Smart Codex of look-alikes") { dismissThen(lookAlikes) }
        }
    }
}

@Composable
private fun PostSheetShortcuts(
    post: Post,
    actions: PostMenuActions,
    saveLabel: String,
    toggleLike: (Post) -> Unit,
    saveToCodex: (Post) -> Unit,
    saveToDevice: (Post) -> Unit,
    dismissThen: (() -> Unit) -> Unit,
) {
    val share = actions.shareFor(post)
    PostShortcutBar(
        post,
        liked = post.id in actions.likedPostIds.value,
        onToggleLike = { dismissThen { toggleLike(post) } },
        onSaveToCodex = { dismissThen { saveToCodex(post) } },
        onDownload = { dismissThen { saveToDevice(post) } },
        onShare = share?.let { { dismissThen(it) } },
        saveLabel = saveLabel,
        hideUnavailableShare = true,
    )
}

internal val Post.menuTitle: String
    get() = displayTitleOrNull() ?: authorName?.trim()?.takeIf(String::isNotBlank) ?: id.source.displayName()

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PostActionHeader(
    post: Post,
    showPostId: Boolean = false,
    creator: HeaderLink? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val pageCount = maxOf(post.mediaCount ?: 1, post.media.size)
    val hasOwnTitle = post.displayTitleOrNull() != null
    ActionMenuHeader(
        titleLink = creator?.takeUnless { hasOwnTitle },
        title = post.menuTitle,
        image = { modifier ->
            PostThumbnail(post, modifier)
        },
        details = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                SourceIcon(post.id.source)
                if (hasOwnTitle) creator?.let { HeaderLinkText(it, MaterialTheme.typography.bodySmall) }
                if (pageCount > 1) ActionMenuDetailText("$pageCount pages")
                if (showPostId) ActionMenuDetailText(post.id.sourcePostId)
            }
        },
        trailing = trailing,
    )
}

@Composable
fun PostThumbnail(post: Post, modifier: Modifier, cachedOnly: Boolean = false) {
    val context = LocalContext.current
    val request = remember(context, post.preview, post.id.source, cachedOnly) { postThumbnailRequest(context, post, cachedOnly) }
    AsyncImage(request, null, modifier, contentScale = ContentScale.Crop)
}

internal fun postThumbnailRequest(context: Context, post: Post, cachedOnly: Boolean): ImageRequest? {
    val location = post.preview.localPath ?: post.preview.url ?: return null
    val request = buildViewerImageRequest(context, location, post.id.source, staticAnimatedWebPFrame = true)
    return if (cachedOnly) request.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build() else request
}
