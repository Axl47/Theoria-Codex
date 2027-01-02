package com.theoriacodex.app.recommend

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.tags.TagActionMenu
import com.theoriacodex.app.tags.TagChipAction
import com.theoriacodex.app.ui.components.TrailChip
import kotlinx.coroutines.flow.first

internal fun forYouLaneActions(lane: ForYouLaneChoice, owner: ForYouDeckViewModel): List<TagChipAction> = listOf(
    TagChipAction("Play") { owner.playLane(lane.laneId) },
    if (lane.softened) TagChipAction("Show more of this") { owner.showMore(lane.laneId) }
    else TagChipAction("Show less of this") { owner.showLess(lane.laneId) },
) + if (lane.mood) {
    listOf(TagChipAction("Edit mood") { owner.moods.edit(true) }, TagChipAction("Remove", owner.moods::drop))
} else {
    listOf(TagChipAction("Snooze for today") { owner.snooze(lane.laneId) })
}

@Composable
internal fun ForYouLaneChip(
    label: String,
    icon: ImageVector?,
    container: Color,
    content: Color,
    onClick: () -> Unit,
    actions: List<TagChipAction>,
    modifier: Modifier = Modifier,
    onClickLabel: String = "Open $label",
) {
    var open by remember { mutableStateOf(false) }
    Box {
        TrailChip(
            label, icon, container, content, onClickLabel = onClickLabel, onClick = onClick, modifier = modifier,
            onLongClick = { open = true }.takeIf { actions.isNotEmpty() },
        )
        TagActionMenu(open, actions) { open = false }
    }
}

@Composable
internal fun ForYouPlayEffect(owner: ForYouDeckViewModel, onPlayPost: ForYouPlayPost) {
    val play by owner.playRequest.collectAsStateWithLifecycle()
    DisposableEffect(owner) { onDispose { owner.dropPlay() } }
    LaunchedEffect(play) {
        val level = play ?: return@LaunchedEffect
        try {
            val first = level.feed.first { it.posts.isNotEmpty() || it.pageFailed || !(it.canLoadMore || it.loadingMore) }.posts.firstOrNull()
            if (first != null && owner.takePlay(level)) onPlayPost(level, first.id) { owner.levels.value.lastOrNull() === level }
        } finally {
            owner.cancelPlay(level)
        }
    }
}
