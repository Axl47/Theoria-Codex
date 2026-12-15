package com.theoriacodex.app.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.TrailFork
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.app.ui.navigation.request
import com.theoriacodex.app.ui.navigation.trailForks
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey

@Composable
internal fun ViewerTrailRow(
    post: Post,
    levelPosts: List<Post>,
    trail: ViewerTrail,
    creatorBrowsing: CreatorBrowsing,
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
    val chips = rememberTrailChips(post, trail, creatorBrowsing, opener, similarSupported, affinity, feedShare)
    val active = forks.busy ?: forks.failed
    val shown = if (active == null || chips.any { it.key == active.key }) chips else listOf(active) + chips
    val canAdd = opener != TrailOpener.None
    if (shown.isEmpty() && !canAdd) return
    var adding by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    ScrollActiveChipIntoView(listState, active, forks.failed, shown)
    val start: (TrailFork) -> Boolean = { chip ->
        onInteraction()
        forks.open(chip, post.id) { opener.openTrail(chip.request(post, trail.levelQuery)) }
    }
    LazyRow(
        modifier.fillMaxWidth().testTag("viewer-trail-row"),
        state = listState,
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(TrailChipGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(shown, key = { it.key }) { chip ->
            val more = listOfNotNull(librarySimilar?.let { TagChipAction(LIBRARY_SIMILAR_ACTION, it) }.takeIf { chip == TrailFork.Similar })
            ViewerForkChip(chip, post.id.source, forks, more) { start(chip) }
        }
        if (canAdd) item(key = "add") {
            ViewerTrailIconButton(Icons.Default.Add, "Add tag", "viewer-trail-add", enabled = forks.busy == null) { onInteraction(); adding = true }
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
    creatorBrowsing: CreatorBrowsing,
    opener: TrailOpener,
    similarSupported: Boolean,
    affinity: TagAffinityInputs,
    feedShare: Map<String, Double>,
) = remember(post, affinity, feedShare, trail, similarSupported, creatorBrowsing, opener) {
    if (opener == TrailOpener.None) emptyList() else trailForks(
        creatorProfileActions(post, creatorBrowsing).firstNotNullOfOrNull { it.profile },
        similarSupported,
        tagAffinities(post, affinity, feedShare),
        trail.levelQuery?.includeTags.orEmpty(),
    ).filterNot { it.request(post, trail.levelQuery).trailKey() == trail.levelTrailKey }
}

@Composable
private fun ScrollActiveChipIntoView(listState: LazyListState, active: TrailFork?, failed: TrailFork?, shown: List<TrailFork>) {
    LaunchedEffect(active?.key, failed?.key) {
        val index = shown.indexOfFirst { it.key == active?.key }
        if (index >= 0 && !listState.fullyShows(index)) listState.animateScrollToItem(index)
    }
}

private fun LazyListState.fullyShows(index: Int): Boolean = layoutInfo.let { info ->
    info.visibleItemsInfo.any { it.index == index && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
}

@Composable
private fun ViewerForkChip(chip: TrailFork, source: SourceKey, forks: ViewerTrailForks, more: List<TagChipAction>, onClick: () -> Unit) {
    val save = (chip as? TrailFork.Tag)?.let { rememberSavedTagAction(it.source ?: source, it.tag) }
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
        TagActionMenu(menuOpen, actions, Modifier.feedsViewerActivity()) { menuOpen = false }
    }
}

private fun failedLabel(empty: Boolean): String = if (empty) "No other posts" else "Couldn't load"

@Composable
internal fun HoldChrome(forks: ViewerTrailForks) {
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
        val chip = TrailFork.Tag(tag.value, tag.source.takeIf { it != post.id.source })
        forks.open(chip, post.id) { opener.openTrail(chip.request(post, trail.levelQuery)) }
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
