package com.theoriacodex.app.recommend

import com.theoriacodex.app.ui.components.hidesOnScroll
import com.theoriacodex.app.ui.components.ScrollChromeBox
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.codex.ChosenCodex
import com.theoriacodex.app.related.RelatedShelfBinding
import com.theoriacodex.app.search.StatusRow
import com.theoriacodex.app.ui.TabBackHandler
import com.theoriacodex.app.triage.TriageCardSupport
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.FeedPostActionSheet
import com.theoriacodex.app.ui.components.ForgetRetainedFeedsEffect
import com.theoriacodex.app.ui.components.windowIsSidewaysPhone
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey

class ForYouScreenConfig(
    val sortMode: SortMode,
    val media: ForYouMedia,
    val grid: Boolean,
    val creatorBrowsing: CreatorBrowsing,
    val durations: FeedDurations,
    val support: TriageCardSupport,
    val isSearchSaved: (Query) -> Boolean = { false },
) {
    val filtered: Boolean get() = sortMode != SortMode.NEWEST || media != ForYouMedia.Any
}

typealias ForYouPlayPost = (level: ForYouLevel, post: PostId, owns: () -> Boolean) -> Unit

class ForYouDeckCallbacks(
    val onSelectProfile: (profileId: String) -> Unit,
    val onSelectSources: (Set<SourceKey>) -> Unit,
    val onSelectSort: (SortMode) -> Unit,
    val onAnimatedOnlyChange: (Boolean) -> Unit,
    val onStillsOnlyChange: (Boolean) -> Unit,
    val onResetFilters: () -> Unit,
    val onGridChange: (Boolean) -> Unit,
    val onOpenPost: (level: ForYouLevel, post: PostId, scrollOffsetHint: Int) -> Unit,
    val onPlayPost: ForYouPlayPost,
    val onPickCodex: (post: Post, onPick: (ChosenCodex) -> Unit) -> Unit,
    val onSaveSearch: (Query) -> Unit,
    val onOpenSourceAccounts: () -> Unit,
    val onGoToSearch: () -> Unit,
)

@Composable
fun ForYouDeckScreen(
    owner: ForYouDeckViewModel,
    config: ForYouScreenConfig,
    related: RelatedShelfBinding,
    callbacks: ForYouDeckCallbacks,
    modifier: Modifier = Modifier,
) {
    val state by owner.state.collectAsStateWithLifecycle()
    val levels by owner.levels.collectAsStateWithLifecycle()
    val level = levels.last()
    val onTrail = levels.size > 1
    var trail by remember { mutableStateOf(ForYouTrail(emptyList(), null)) }
    if (onTrail) trail = ForYouTrail(levels.map { ForYouCrumb(it.id, it.label) }, level.query)
    var showFilters by remember { mutableStateOf(false) }
    var actionPost by remember { mutableStateOf<Post?>(null) }
    ForgetRetainedFeedsEffect(LEVEL_ID_PREFIX, levels.mapTo(mutableSetOf(), ForYouLevel::id))
    TabBackHandler(enabled = onTrail) { owner.popTo(levels.lastIndex - 1) }
    ForYouPlayEffect(owner, callbacks.onPlayPost)

    val sideways = windowIsSidewaysPhone() && !config.grid
    val trailAndFailures = @Composable { ForYouTrailAndFailures(owner, state, trail, onTrail, sideways, config, callbacks) }

    ScrollChromeBox(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), enabled = config.grid) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(CARD_SHARE).zIndex(1f)) {
                if (!sideways) Column(Modifier.hidesOnScroll()) {
                    ForYouBar(state, level, config, callbacks, onRefresh = owner::rebuild, onShowFilters = { showFilters = true })
                    trailAndFailures()
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    key(level.id.takeIf { config.grid }, config.grid) {
                        ForYouBody(owner, state, level, config, related, callbacks, sideways) { actionPost = it }
                    }
                }
            }
            if (sideways) ForYouSideColumn(owner, state, level, config, callbacks, { showFilters = true }, Modifier.weight(1f - CARD_SHARE), trailAndFailures)
        }
    }

    actionPost?.let { post ->
        FeedPostActionSheet(
            post, { actionPost = null }, callbacks.onGoToSearch,
            onShowRelated = { related.controller.show(post) },
        )
    }
    if (showFilters || state.mood.editing) {
        ForYouFilterSheet(
            config, callbacks, mix = state.takeUnless { onTrail },
            laneActions = { forYouLaneActions(it, owner) }, onFocusLane = owner::focusLane, onWakeLane = owner::wake,
            moodCallbacks = MoodCallbacks(owner.moods::deal, onEdit = { owner.moods.edit(true) }, onRemove = owner.moods::drop),
            onReset = {
                callbacks.onResetFilters()
                owner.warmLanes()
                owner.moods.drop()
            },
            onDismiss = { showFilters = false; owner.moods.edit(false) },
        )
    }
}

@Composable
private fun ForYouSideColumn(
    owner: ForYouDeckViewModel,
    state: ForYouDeckUiState,
    level: ForYouLevel,
    config: ForYouScreenConfig,
    callbacks: ForYouDeckCallbacks,
    onShowFilters: () -> Unit,
    modifier: Modifier,
    trailAndFailures: @Composable () -> Unit,
) = Column(modifier.fillMaxHeight().padding(end = 12.dp)) {
    ForYouScopeChips(state, callbacks, Modifier.fillMaxWidth().padding(top = 8.dp))
    trailAndFailures()
    Box(Modifier.weight(1f).fillMaxWidth()) { ForYouCardDetails(owner, level, state.lanes, config.creatorBrowsing) }
    ForYouDeckButtons(level, config, callbacks, onRefresh = owner::rebuild, onShowFilters)
}

@Composable
private fun ForYouTrailAndFailures(
    owner: ForYouDeckViewModel,
    state: ForYouDeckUiState,
    trail: ForYouTrail,
    onTrail: Boolean,
    sideways: Boolean,
    config: ForYouScreenConfig,
    callbacks: ForYouDeckCallbacks,
) {
    AnimatedVisibility(onTrail, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val query = trail.query
        ForYouCrumbs(
            trail.crumbs, onCrumb = owner::popTo, saved = query != null && config.isSearchSaved(query),
            onSaveSearch = query?.let { { callbacks.onSaveSearch(it) } },
        )
    }
    if (!onTrail && state.failures.isNotEmpty()) {
        Box(Modifier.fillMaxWidth().padding(horizontal = if (sideways) 0.dp else 12.dp)) {
            StatusRow(state.failures, onRetrySource = owner::retrySource, onOpenAccounts = callbacks.onOpenSourceAccounts)
        }
    }
}

private const val CARD_SHARE = 0.57f

private data class ForYouTrail(val crumbs: List<ForYouCrumb>, val query: Query?)
