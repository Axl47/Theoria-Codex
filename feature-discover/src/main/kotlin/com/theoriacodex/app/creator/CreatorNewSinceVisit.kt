package com.theoriacodex.app.creator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

data class CreatorSeenSnapshot(val creator: CreatorProfile, val seenMarkKeys: Set<String>)

internal fun newSinceVisitBoundary(posts: List<Post>, seenMarkKeys: Set<String>): PostId? {
    val index = posts.indexOfFirst { it.id.markKey() in seenMarkKeys }
    return posts.getOrNull(index)?.id?.takeIf { index > 0 }
}

@Composable
internal fun rememberNewSinceVisit(feed: AccountFeed, posts: List<Post>, seenAtOpen: Set<String>?): PostId? =
    remember(feed, posts, seenAtOpen) {
        seenAtOpen?.takeIf { feed == AccountFeed.UPLOADS }?.let { newSinceVisitBoundary(posts, it) }
    }

@Composable
internal fun NewSinceVisitDivider() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f))
        Text("Already seen", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f))
    }
}
