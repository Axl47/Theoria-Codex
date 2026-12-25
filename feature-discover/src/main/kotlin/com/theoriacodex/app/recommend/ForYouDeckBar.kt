package com.theoriacodex.app.recommend

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.search.sortModeLabel
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.tags.TagChipAction
import com.theoriacodex.app.ui.components.FeedFilterSheet
import com.theoriacodex.app.ui.components.FilterChoiceChip
import com.theoriacodex.app.ui.components.FilterSection
import com.theoriacodex.app.ui.navigation.LocalHiddenTagsOpener
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.domain.model.SortMode

@Composable
internal fun ForYouBar(
    state: ForYouDeckUiState,
    level: ForYouLevel,
    config: ForYouScreenConfig,
    callbacks: ForYouDeckCallbacks,
    onRefresh: () -> Unit,
    onShowFilters: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ForYouScopeChips(state, callbacks, Modifier.weight(1f))
        ForYouDeckButtons(level, config, callbacks, onRefresh, onShowFilters)
    }
}

@Composable
internal fun ForYouScopeChips(state: ForYouDeckUiState, callbacks: ForYouDeckCallbacks, modifier: Modifier = Modifier) = SharedWidthRow(modifier) {
    ForYouProfileChip(state.profiles, state.activeProfileId, callbacks.onSelectProfile)
    ForYouSourceChip(state.availableSources, state.selectedSources, callbacks.onSelectSources)
}

@Composable
internal fun ForYouDeckButtons(
    level: ForYouLevel,
    config: ForYouScreenConfig,
    callbacks: ForYouDeckCallbacks,
    onRefresh: () -> Unit,
    onShowFilters: () -> Unit,
) {
    val deck by level.deck.state.collectAsStateWithLifecycle()
    Row {
        if (!config.grid) {
            IconButton(level.deck::undo, Modifier.testTag(FOR_YOU_UNDO_TAG), enabled = deck.last != null) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
            }
        }
        FiltersButton(config.filtered, onShowFilters)
        ViewOptionsButton(config.grid, callbacks.onGridChange, onRefresh.takeIf { level.fork == null })
    }
}

@Composable
private fun ViewOptionsButton(grid: Boolean, onGridChange: (Boolean) -> Unit, onRefresh: (() -> Unit)?) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton({ expanded = true }, Modifier.testTag(FOR_YOU_VIEW_OPTIONS_TAG)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "View options")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(if (grid) "Switch to deck" else "Switch to grid") },
                onClick = {
                    expanded = false
                    onGridChange(!grid)
                },
                modifier = Modifier.testTag(FOR_YOU_VIEW_TOGGLE_TAG),
            )
            if (onRefresh != null) {
                DropdownMenuItem(
                    text = { Text("Refresh") },
                    onClick = {
                        expanded = false
                        onRefresh()
                    },
                    modifier = Modifier.testTag(FOR_YOU_REFRESH_TAG),
                )
            }
        }
    }
}

@Composable
private fun FiltersButton(active: Boolean, onClick: () -> Unit) {
    IconButton(onClick, Modifier.testTag(FOR_YOU_FILTERS_TAG)) {
        BadgedBox(badge = { if (active) Badge(Modifier.testTag(FOR_YOU_FILTERS_ACTIVE_TAG)) }) {
            Icon(Icons.Filled.Tune, contentDescription = if (active) "Filters, active" else "Filters")
        }
    }
}

@Composable
internal fun ForYouFilterSheet(
    config: ForYouScreenConfig,
    callbacks: ForYouDeckCallbacks,
    mix: ForYouDeckUiState?,
    laneActions: (ForYouLaneChoice) -> List<TagChipAction>,
    onFocusLane: (laneId: String) -> Unit,
    onWakeLane: (ForYouLaneDialKey) -> Unit,
    moodCallbacks: MoodCallbacks,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hiddenTags = LocalHiddenTagsOpener.current
    val editing = mix?.mood?.takeIf(ForYouMood::editing)
    val field: (@Composable () -> Unit)? = editing?.let { mood -> { MoodField(mood, moodCallbacks.onDeal, onDismiss) } }
    FeedFilterSheet(onDismiss = onDismiss, onReset = onReset, instead = field) {
        val mood = mix?.mood?.takeIf { it.offered || it.sentence != null }
        if (mix != null && (mood != null || mix.lanes.isNotEmpty() || mix.snoozed.isNotEmpty())) {
            FilterSection("Mix") {
                if (mood != null) MoodChip(mood.sentence, moodCallbacks)
                mix.lanes.filterNot(ForYouLaneChoice::mood).forEach { lane ->
                    MixLaneChip(lane, laneActions(lane)) {
                        onDismiss()
                        onFocusLane(lane.laneId)
                    }
                }
                mix.snoozed.forEach { lane -> SnoozedLaneChip(lane.label(among = mix.snoozed)) { onWakeLane(lane) } }
            }
        }
        FilterSection("Sort") {
            SortMode.entries.forEach { mode ->
                FilterChoiceChip(sortModeLabel(mode), config.sortMode == mode) { callbacks.onSelectSort(mode) }
            }
        }
        FilterSection("Show") {
            val animated = config.media == ForYouMedia.Animated
            val stills = config.media == ForYouMedia.Stills
            FilterChoiceChip("Animated only", animated) { callbacks.onAnimatedOnlyChange(!animated) }
            FilterChoiceChip("Stills only", stills) { callbacks.onStillsOnlyChange(!stills) }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) {
                    onDismiss()
                    hiddenTags.openHiddenTags()
                }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Hidden", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MixLaneChip(lane: ForYouLaneChoice, actions: List<TagChipAction>, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val state = listOfNotNull("Cooled".takeIf { lane.cooled }, "Showing less".takeIf { lane.softened }).joinToString()
    ForYouLaneChip(
        lane.label, icon = Icons.AutoMirrored.Filled.TrendingDown.takeIf { lane.softened }, container = colors.surfaceContainerHigh, content = colors.onSurface, onClick = onClick, actions = actions,
        modifier = Modifier
            .testTag("$FOR_YOU_MIX_LANE_TAG_PREFIX${lane.laneId}")
            .alpha(if (lane.cooled) COOLED_ALPHA else 1f)
            .semantics { if (state.isNotEmpty()) stateDescription = state },
    )
}

@Composable
private fun SnoozedLaneChip(label: String, onWake: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ForYouLaneChip(
        label, icon = Icons.Outlined.Snooze, container = colors.surfaceContainerHigh, content = colors.onSurface, onClick = onWake, actions = emptyList(),
        modifier = Modifier.alpha(COOLED_ALPHA).semantics { stateDescription = "Snoozed" }, onClickLabel = "Wake $label",
    )
}

private fun ForYouLaneDialKey.label(among: Set<ForYouLaneDialKey>): String {
    val name = tag.replace('_', ' ')
    return if (among.count { it.tag == tag } > 1) "$name · ${source.displayName()}" else name
}

private const val COOLED_ALPHA = 0.45f

const val FOR_YOU_MIX_LANE_TAG_PREFIX = "for-you-mix-lane-"
const val FOR_YOU_REFRESH_TAG = "for-you-refresh"
const val FOR_YOU_VIEW_OPTIONS_TAG = "for-you-view-options"
const val FOR_YOU_UNDO_TAG = "for-you-undo"
const val FOR_YOU_VIEW_TOGGLE_TAG = "for-you-view-toggle"
const val FOR_YOU_FILTERS_TAG = "for-you-filters"
const val FOR_YOU_FILTERS_ACTIVE_TAG = "for-you-filters-active"
