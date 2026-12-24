package com.theoriacodex.app.viewer

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.runtime.Immutable
import com.theoriacodex.app.related.LocalRelatedPostsSupport
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.codex.PreloadCodexSaveRelevance
import com.theoriacodex.app.comments.CommentsView
import com.theoriacodex.app.comments.ViewerComments
import com.theoriacodex.app.comments.commentsSection
import com.theoriacodex.app.tags.PostTagSectionState
import com.theoriacodex.app.tags.PostTagSheetExtras
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.theoriacodex.app.comments.AuthorDestination
import com.theoriacodex.domain.adapter.CreatorBrowsing
import kotlinx.coroutines.delay
import com.theoriacodex.app.creator.CreatorProfileAction
import com.theoriacodex.app.creator.creatorProfileActions
import com.theoriacodex.app.tags.LocalPostTagSearchActions
import com.theoriacodex.app.tags.PostTagActionSection
import com.theoriacodex.app.ui.components.HeaderLink
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.components.PostActionHeader
import com.theoriacodex.app.ui.components.PostMenuAction
import com.theoriacodex.app.ui.components.PostOverflowButton
import com.theoriacodex.app.ui.components.PostShortcut
import com.theoriacodex.app.ui.components.PostShortcutBar
import com.theoriacodex.app.ui.components.PostShortcutSurface
import com.theoriacodex.app.ui.components.shareFor
import com.theoriacodex.app.ui.components.postOverflowActions
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.Query

private const val COMMENT_HIGHLIGHT_MS = 1400L

@Composable
private fun rememberHighlightedComment(post: Post, comments: ViewerComments): String? {
    var highlighted by remember(post.id) { mutableStateOf<String?>(null) }
    val focusKey = comments.stateOf(post)?.focusKey
    LaunchedEffect(focusKey) {
        if (focusKey != null) {
            highlighted = focusKey
            comments.actions.focusShown(post)
        }
    }
    LaunchedEffect(highlighted) {
        if (highlighted != null) {
            delay(COMMENT_HIGHLIGHT_MS)
            highlighted = null
        }
    }
    return highlighted
}

private fun commentsView(
    comments: ViewerComments,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    highlightKey: String?,
    creatorBrowsing: CreatorBrowsing,
    controls: ViewerControls,
    onAction: (ViewerAction) -> Unit,
) = CommentsView(
    collapsed, onToggleCollapsed, comments.order, comments.onOrderSelected,
    highlightKey = highlightKey,
    creatorBrowsing = creatorBrowsing,
    onOpenAuthor = { destination ->
        when (destination) {
            is AuthorDestination.CreatorPage -> {
                controls.setPlaybackEnabled(false)
                onAction(ViewerAction.OpenCreator(destination.profile))
                controls.setInfoSheetVisible(false)
            }
            is AuthorDestination.Browser -> comments.onOpenUrl(destination.url)
        }
    },
    onOpenUrl = comments.onOpenUrl,
)

@Composable
internal fun OpenInfoSheetForFocusedComment(comments: ViewerComments, post: Post, infoSheetVisible: Boolean, controls: ViewerControls) {
    val focusKey = comments.stateOf(post)?.focusKey
    LaunchedEffect(focusKey) {
        if (focusKey != null && !infoSheetVisible) controls.openInfoSheetAtComments()
    }
}


@Composable
internal fun ViewerInfoSheet(
    selection: ViewerSelection,
    controls: ViewerControls,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
    series: ViewerSeries?,
    videoPositions: ViewerVideoPositions,
    saveToCodexQuery: Query?,
    contextActions: ViewerContextActions,
    comments: ViewerComments,
    trail: ViewerTrail = ViewerTrail.None,
    grabber: ViewerPictureGrabber? = null,
) {
    val post = selection.post
    if (series != null) {
        val currentSpot = {
            seriesShareSpot(series, selection.mediaIndex, videoPositions.livePosition(ViewerMediaKey(post.id, selection.mediaIndex)))
        }
        val onShare = host.onShareSeriesEntry?.let { share ->
            { chosen: SeriesShareSpot? ->
                share(post, chosen)
                controls.setInfoSheetVisible(false)
            }
        }
        AdaptiveViewerInfo(onDismiss = { controls.setInfoSheetVisible(false) }) { close ->
            val onLookUp = grabber?.let { grab ->
                {
                    grab.grab(series, post, selection.media)
                    controls.setInfoSheetVisible(false)
                }
            }
            ViewerChapterActions(post, currentSpot, onShare, onLookUp, close) {
                if (series is ViewerSeries.Watching) {
                    restartViewerEpisode(post, controls, host.onAction)
                } else {
                    controls.jumpToMedia(post.id, 0)
                    controls.setInfoSheetVisible(false)
                }
            }
        }
    } else {
        PostInfoSheet(selection, controls, host, config, saveToCodexQuery, contextActions, comments, trail)
    }
}

@Composable
private fun PostInfoSheet(
    selection: ViewerSelection,
    controls: ViewerControls,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
    saveToCodexQuery: Query?,
    contextActions: ViewerContextActions,
    comments: ViewerComments,
    trail: ViewerTrail,
) {
    val post = selection.post
    val onAction = host.onAction
    val searchActions = LocalPostTagSearchActions.current
    PreloadCodexSaveRelevance(post, saveToCodexQuery)
    val openedAtComments = remember(post.id) { controls.infoSheetTarget == InfoSheetTarget.Comments }
    val tagsStartCollapsed = remember(post.id) { comments.countOf(post) != null }
    val tagsState = remember(post.id) { PostTagSectionState(tagsStartCollapsed) }
    DisposableEffect(Unit) { onDispose { controls.resetInfoSheetTarget() } }
    val commentsState = comments.stateOf(post)
    val nowEpochMs = remember { System.currentTimeMillis() }
    var commentsCollapsed by remember(post.id) { mutableStateOf(false) }
    val highlightedComment = rememberHighlightedComment(post, comments)
    val onFork = rememberViewerTagFork(controls.trailForks, post, saveToCodexQuery) { controls.setInfoSheetVisible(false); controls.markInteraction() }
    val librarySimilar = rememberLibrarySimilarFork(controls.trailForks, post) { controls.markInteraction() }
    AdaptiveViewerInfo(onDismiss = { controls.setInfoSheetVisible(false) }) { close ->
        PostTagActionSection(
            header = {
                ViewerInfoActions(
                    selection, post.id in config.likedPostIds, controls, config.creatorBrowsing, onAction, host.onGoToSearch,
                    host.onOpenCreatorFallback, contextActions, librarySimilar, close,
                )
            },
            state = tagsState,
            post = post,
            onAddIncludeTerm = { term ->
                onAction(ViewerAction.IncludeTag(PostTaxonomyTerm(term.value, term.facet, term.sourceNamespace)))
                true
            },
            onAddExcludeTerm = { term ->
                onAction(ViewerAction.ExcludeTag(PostTaxonomyTerm(term.value, term.facet, term.sourceNamespace)))
                true
            },
            onSearch = {
                searchActions.applyDraft()
                controls.setPlaybackEnabled(false)
                host.onGoToSearch()
                controls.setInfoSheetVisible(false)
            },
            sheetExtras = PostTagSheetExtras(
                tagsInitiallyCollapsed = tagsStartCollapsed,
                scrollToAfterTags = openedAtComments,
                scrollToKey = highlightedComment,
                filterBehindIcon = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
                onFork = onFork,
                trailActions = rememberViewerTagTrailActions(trail, post, onFork),
                levelQuery = saveToCodexQuery,
                afterTags = {
                    commentsState?.let { state ->
                        val view = commentsView(
                            comments, commentsCollapsed, { commentsCollapsed = !commentsCollapsed }, highlightedComment,
                            config.creatorBrowsing, controls, onAction,
                        )
                        commentsSection(post, state, comments.countOf(post), comments.actions, nowEpochMs, view)
                    }
                },
            ),
        )
    }
}

@Immutable
class ViewerContextActions(
    val showRelated: ((Post) -> Unit)? = null,
    val removeFromCodex: ((Post) -> Unit)? = null,
)

@Composable
private fun ViewerInfoActions(
    selection: ViewerSelection,
    liked: Boolean,
    controls: ViewerControls,
    creatorBrowsing: CreatorBrowsing,
    onAction: (ViewerAction) -> Unit,
    onGoToSearch: () -> Unit,
    onOpenCreatorFallback: ((Post) -> Unit)?,
    contextActions: ViewerContextActions,
    librarySimilar: (() -> Unit)?,
    close: (@Composable () -> Unit)?,
) {
    val post = selection.post
    val creators = if (onOpenCreatorFallback != null) creatorProfileActions(post, creatorBrowsing) else emptyList()
    fun closeThen(action: () -> Unit) {
        action()
        controls.setInfoSheetVisible(false)
    }
    fun openCreator(creator: CreatorProfileAction) {
        controls.setPlaybackEnabled(false)
        creator.profile?.let { onAction(ViewerAction.OpenCreator(it)) } ?: onOpenCreatorFallback?.invoke(post)
    }
    val menuActions = LocalPostMenuActions.current
    val share = menuActions.shareFor(post)
    val relatedSupported = LocalRelatedPostsSupport.current(post.id.source)
    val moreActions = buildList {
        contextActions.showRelated?.takeIf { relatedSupported }?.let { show ->
            add(PostMenuAction("More like this", Icons.Default.AutoAwesome) { show(post) })
        }
        librarySimilar?.let { add(PostMenuAction(LIBRARY_SIMILAR_ACTION, Icons.Default.AutoAwesome, it)) }
        addAll(
            postOverflowActions(
                post, menuActions, creators, ::openCreator,
                onStartOver = if (selection.mediaIndex > 0) ({ controls.jumpToMedia(post.id, 0) }) else null,
                onGoToSearch = { controls.setPlaybackEnabled(false); onGoToSearch() },
            ),
        )
    }
    Column {
        PostActionHeader(
            post,
            showPostId = true,
            creator = creators.firstOrNull()?.let { creator -> HeaderLink(creator.label) { closeThen { openCreator(creator) } } },
            trailing = {
                Row {
                    PostOverflowButton(
                        moreActions, ::closeThen,
                        onRemove = contextActions.removeFromCodex?.let { remove -> { remove(post) } },
                    )
                    close?.invoke()
                }
            },
        )
        PostShortcutBar(
            post,
            liked = liked,
            onToggleLike = { onAction(ViewerAction.ToggleLike) },
            onSaveToCodex = { closeThen { onAction(ViewerAction.Save) } },
            onDownload = { closeThen { onAction(ViewerAction.Download) } },
            onShare = share?.let { { closeThen(it) } },
            canDownload = selection.canDownload,
        )
    }
}

@Composable
internal fun ViewerChapterActions(
    post: Post,
    currentSpot: () -> SeriesShareSpot?,
    onShare: ((SeriesShareSpot?) -> Unit)?,
    onLookUp: (() -> Unit)? = null,
    close: (@Composable () -> Unit)? = null,
    onStartOver: () -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        PostActionHeader(post, trailing = close)
        PostShortcutSurface {
            PostShortcut(Icons.Default.Replay, "Start over", "Start over", onClick = onStartOver)
            onShare?.let { share -> ViewerSeriesShareAction(currentSpot, share) }
            onLookUp?.let { PostShortcut(Icons.Default.ImageSearch, "Look up", "Look up", onClick = it) }
        }
    }
}

@Composable
private fun ViewerSeriesShareAction(currentSpot: () -> SeriesShareSpot?, onShare: (SeriesShareSpot?) -> Unit) {
    var captured by remember { mutableStateOf<SeriesShareSpot?>(null) }
    Box(propagateMinConstraints = true) {
        PostShortcut(Icons.Default.Share, "Share", "Share") { currentSpot()?.let { captured = it } ?: onShare(null) }
        captured?.let { chosen ->
            DropdownMenu(expanded = true, onDismissRequest = { captured = null }, modifier = Modifier.feedsViewerActivity()) {
                DropdownMenuItem(text = { Text(chosen.wholeLabel) }, onClick = { captured = null; onShare(null) })
                DropdownMenuItem(text = { Text(chosen.label) }, onClick = { captured = null; onShare(chosen) })
            }
        }
    }
}
