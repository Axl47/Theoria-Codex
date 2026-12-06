package com.theoriacodex.app.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.theoriacodex.app.tags.TagActionMenu
import com.theoriacodex.app.tags.TagChipAction
import com.theoriacodex.app.tags.rememberSavedTagAction
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.creator.creatorProfileActions
import com.theoriacodex.app.recommend.LocalTagAffinityInputs
import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.app.recommend.feedTagShare
import com.theoriacodex.app.recommend.tagAffinities
import com.theoriacodex.app.related.LocalLibraryLikenessReady
import com.theoriacodex.app.related.LocalRelatedPostsSupport
import com.theoriacodex.app.related.similarTrailAvailable
import com.theoriacodex.app.ui.components.TrailChip
import com.theoriacodex.app.ui.components.TrailChipGap
import com.theoriacodex.app.ui.components.TrailCrumb
import com.theoriacodex.app.ui.components.TrailCrumbArrow
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.TrailFork
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.app.ui.navigation.request
import com.theoriacodex.app.ui.navigation.trailForks
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey

@Composable
internal fun ViewerTrailRow(
    post: Post,
    levelPosts: List<Post>,
    trail: ViewerTrail,
    creatorBrowsingSources: Set<SourceKey>,
    forks: ViewerTrailForks,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val opener = LocalTrailOpener.current
    val similarSupported = similarTrailAvailable(post.id.source)
    val onlineSimilar = LocalRelatedPostsSupport.current(post.id.source)
    val librarySimilar = rememberLibrarySimilarFork(forks, post, onInteraction)?.takeIf { onlineSimilar }
    val affinity by LocalTagAffinityInputs.current.collectAsStateWithLifecycle()
    val feedShare = remember(levelPosts) { feedTagShare(levelPosts) }
    val chips = rememberTrailChips(post, trail, creatorBrowsingSources, opener, similarSupported, affinity, feedShare)
    val active = forks.busy ?: forks.failed
    val shown = if (active == null || chips.any { it.key == active.key }) chips else listOf(active) + chips
    val crumbs = trail.crumbs.takeIf { it.size > 1 }.orEmpty()
    val canAdd = opener != TrailOpener.None
    val searchActions = LocalTrailSearchActions.current
    val searchQuery = trail.searchQuery(searchActions)
    if (crumbs.isEmpty() && shown.isEmpty() && !canAdd && searchQuery == null) return
    var adding by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    ScrollActiveChipIntoView(listState, active, forks.failed, shown, crumbs.size)
    val start: (TrailFork) -> Boolean = { chip ->
        onInteraction()
        forks.open(chip, post.id) { opener.openTrail(chip.request(post, trail.levelQuery)) }
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (searchQuery != null) ViewerTrailSearchButtons(searchQuery, searchActions, onInteraction)
        LazyRow(
            Modifier.weight(1f).testTag("viewer-trail-row"),
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(TrailChipGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(crumbs) { index, crumb -> ViewerTrailCrumb(crumb, index, crumbs, trail, forks) }
            items(shown, key = { it.key }) { chip ->
                val more = listOfNotNull(librarySimilar?.let { TagChipAction(LIBRARY_SIMILAR_ACTION, it) }.takeIf { chip == TrailFork.Similar })
                ViewerForkChip(chip, post.id.source, forks, more) { start(chip) }
            }
            if (canAdd) item(key = "add") {
                ViewerTrailIconButton(Icons.Default.Add, "Add tag", "viewer-trail-add", enabled = forks.busy == null) { onInteraction(); adding = true }
            }
        }
    }
    if (adding) {
        HoldChrome(forks)
        TrailTagSheet(post.id.source, onDismiss = { adding = false }) { tag ->
            if (start(TrailFork.Tag(tag))) adding = false
        }
    }
}

@Composable
private fun rememberTrailChips(
    post: Post,
    trail: ViewerTrail,
    creatorBrowsingSources: Set<SourceKey>,
    opener: TrailOpener,
    similarSupported: Boolean,
    affinity: TagAffinityInputs,
    feedShare: Map<String, Double>,
) = remember(post, affinity, feedShare, trail, similarSupported, creatorBrowsingSources, opener) {
    if (opener == TrailOpener.None) emptyList() else trailForks(
        creatorProfileActions(post, creatorBrowsingSources).firstNotNullOfOrNull { it.profile },
        similarSupported,
        tagAffinities(post, affinity, feedShare),
        trail.levelQuery?.includeTags.orEmpty(),
    ).filterNot { it.request(post, trail.levelQuery).trailKey() == trail.levelTrailKey }
}

private fun ViewerTrail.searchQuery(actions: TrailSearchActions) =
    levelQuery.takeIf { crumbs.lastOrNull()?.tag != null && actions != TrailSearchActions.None }

@Composable
private fun ScrollActiveChipIntoView(listState: LazyListState, active: TrailFork?, failed: TrailFork?, shown: List<TrailFork>, before: Int) {
    LaunchedEffect(active?.key, failed?.key) {
        val index = shown.indexOfFirst { it.key == active?.key }
        if (index >= 0 && !listState.fullyShows(before + index)) listState.animateScrollToItem(before + index)
    }
}

private fun LazyListState.fullyShows(index: Int): Boolean = layoutInfo.let { info ->
    info.visibleItemsInfo.any { it.index == index && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
}

@Composable
private fun ViewerTrailCrumb(crumb: ViewerCrumb, index: Int, crumbs: List<ViewerCrumb>, trail: ViewerTrail, forks: ViewerTrailForks) {
    val remove = TagChipAction("Remove from trail") { trail.onRemove(index) }.takeIf { crumbs.removal(index) != null }
    val save = crumb.tag?.let { rememberSavedTagAction(it.source, it.value) }
    val actions = listOfNotNull(remove, save)
    var menuOpen by remember { mutableStateOf(false) }
    if (menuOpen) HoldChrome(forks)
    Box {
        TrailCrumb(
            crumb.label,
            current = index == crumbs.lastIndex,
            color = Color.White,
            dimColor = Color.White.copy(alpha = ViewerVeil.SECONDARY_TEXT_ALPHA),
            arrow = TrailCrumbArrow.After,
            maxWidth = 140.dp,
            verticalPadding = 6.dp,
            testTag = "viewer-trail-crumb-$index",
            onLongClick = { menuOpen = true }.takeIf { actions.isNotEmpty() },
            onLongClickLabel = "Manage ${crumb.label}",
        ) { trail.onCrumb(index) }
        TagActionMenu(menuOpen, actions) { menuOpen = false }
    }
}

@Composable
private fun ViewerForkChip(chip: TrailFork, source: SourceKey, forks: ViewerTrailForks, more: List<TagChipAction>, onClick: () -> Unit) {
    val save = (chip as? TrailFork.Tag)?.let { rememberSavedTagAction(source, it.tag) }
    val actions = listOfNotNull(save) + more
    val busy = forks.busy?.key == chip.key
    val failed = forks.failed?.key == chip.key
    var menuOpen by remember { mutableStateOf(false) }
    if (menuOpen) HoldChrome(forks)
    Box {
        TrailChip(
            if (failed) failedLabel(forks.failedEmpty) else chip.label,
            chip.icon,
            container = ViewerVeil.Capsule,
            content = Color.White,
            onClickLabel = "Start a trail",
            onClick = onClick,
            modifier = Modifier.testTag("viewer-trail-chip-${chip.key}"),
            busy = busy,
            onLongClick = { menuOpen = true }.takeIf { actions.isNotEmpty() },
            onLongClickLabel = "Manage ${chip.label}",
        )
        TagActionMenu(menuOpen, actions) { menuOpen = false }
    }
}

private fun failedLabel(empty: Boolean): String = if (empty) "No other posts" else "Couldn't load"

@Composable
private fun HoldChrome(forks: ViewerTrailForks) {
    DisposableEffect(forks) {
        val release = forks.holdChrome()
        onDispose { release() }
    }
}

@Composable
internal fun ViewerTrailReplay(trail: ViewerTrail, post: Post, forks: ViewerTrailForks) {
    val opener = LocalTrailOpener.current
    val tag = trail.replay ?: return
    LaunchedEffect(tag, post.id) {
        forks.open(TrailFork.Tag(tag.value), post.id) { opener.openTrail(TrailRequest.Tag(tag.value, tag.source, trail.levelQuery, post)) }
    }
}

@Composable
internal fun rememberViewerTagFork(forks: ViewerTrailForks, post: Post, levelQuery: Query?, onStarted: () -> Unit): ((SearchTerm) -> Unit)? {
    val opener = LocalTrailOpener.current
    val latestOnStarted by rememberUpdatedState(onStarted)
    return remember(forks, opener, post, levelQuery) {
        if (opener == TrailOpener.None) return@remember null
        { term ->
            val chip = TrailFork.Tag(term.value)
            if (forks.open(chip, post.id) { opener.openTrail(chip.request(post, levelQuery)) }) latestOnStarted()
        }
    }
}

@Composable
internal fun rememberLibrarySimilarFork(forks: ViewerTrailForks, post: Post, onStarted: () -> Unit): (() -> Unit)? {
    val opener = LocalTrailOpener.current
    val ready = LocalLibraryLikenessReady.current
    val latestOnStarted by rememberUpdatedState(onStarted)
    return remember(forks, opener, post, ready) {
        if (opener == TrailOpener.None || !ready) return@remember null
        { if (forks.open(TrailFork.Similar, post.id) { opener.openTrail(TrailRequest.LibrarySimilar(post)) }) latestOnStarted() }
    }
}

internal const val LIBRARY_SIMILAR_ACTION = "Similar in Library"

@Composable
internal fun rememberViewerTagTrailActions(trail: ViewerTrail, post: Post, fork: ((SearchTerm) -> Unit)?): (SearchTerm) -> List<TagChipAction> =
    remember(trail, post.id.source, fork) {
        if (fork == null) return@remember { emptyList() }
        { term -> trail.tagActions(CrumbTag(term.value, post.id.source)) { fork(term) } }
    }
