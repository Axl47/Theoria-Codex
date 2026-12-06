package com.theoriacodex.app.recommend

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.theoriacodex.app.tags.TagActionMenu
import com.theoriacodex.app.tags.TagChipAction
import com.theoriacodex.app.ui.components.TrailChip

internal fun forYouLaneActions(lane: ForYouLaneChoice, owner: ForYouDeckViewModel): List<TagChipAction> = listOf(
    if (lane.softened) TagChipAction("Show more of this") { owner.showMore(lane.laneId) }
    else TagChipAction("Show less of this") { owner.showLess(lane.laneId) },
    TagChipAction("Snooze for today") { owner.snooze(lane.laneId) },
)

@Composable
internal fun ForYouLaneChip(
    label: String,
    icon: ImageVector?,
    container: Color,
    content: Color,
    onClick: () -> Unit,
    actions: List<TagChipAction>,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        TrailChip(
            label, icon, container, content, onClickLabel = "Open $label", onClick = onClick, modifier = modifier,
            onLongClick = { open = true }.takeIf { actions.isNotEmpty() },
        )
        TagActionMenu(open, actions) { open = false }
    }
}
