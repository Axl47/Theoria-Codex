package com.theoriacodex.app.recommend

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.post.displayTitleOrNull
import com.theoriacodex.app.ui.components.TrailChipGap
import com.theoriacodex.domain.adapter.CreatorBrowsing

@Composable
internal fun ForYouCardDetails(
    owner: ForYouDeckViewModel,
    level: ForYouLevel,
    lanes: List<ForYouLaneChoice>,
    creatorBrowsing: CreatorBrowsing,
) {
    val deck by level.deck.state.collectAsStateWithLifecycle()
    val feed by level.feed.collectAsStateWithLifecycle()
    val feedShare = remember(feed.posts) { feedTagShare(feed.posts) }
    val post = deck.current ?: return
    key(level.id, post.id) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            post.displayTitleOrNull()?.let { title ->
                Text(
                    title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(FOR_YOU_CARD_TITLE_TAG),
                )
            }
            FlowRow(
                Modifier.testTag(FOR_YOU_FORK_ROW_TAG),
                horizontalArrangement = Arrangement.spacedBy(TrailChipGap),
                verticalArrangement = Arrangement.spacedBy(TrailChipGap),
            ) {
                rememberForYouPills(owner, level, post, feedShare, lanes, creatorBrowsing).forEach { ForYouPillChip(it) }
            }
        }
    }
}

const val FOR_YOU_CARD_TITLE_TAG = "for-you-card-title"
