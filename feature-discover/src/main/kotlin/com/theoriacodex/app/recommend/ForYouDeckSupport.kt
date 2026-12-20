package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.TriageFeed
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.map

internal class KeptDeck(val request: ForYouFeedRequest, val posts: List<Post>)

internal data class PlanInputs(
    val profileId: String,
    val hidden: List<ForYouBlacklistEntry>,
    val media: ForYouMedia,
    val codex: CodexLaneSeed?,
    val snoozed: Set<ForYouLaneDialKey>,
)

internal fun ForYouFeedRequest.planInputs() = PlanInputs(settings.activeProfileId, blocked(), media, codex, snoozed)

internal fun ForYouFeedRequest.offers(post: Post): Boolean =
    post.id.source in plannedSources

internal fun TriageFeed.leadingWith(lead: Post): TriageFeed {
    val trail = this
    return object : TriageFeed {
        override val snapshots = trail.snapshots.map { it.copy(posts = listOf(lead) + it.posts) }
        override fun loadNextPage() = trail.loadNextPage()
        override fun retryPage() = trail.retryPage()
    }
}

internal fun TrailRequest.name(): String = when (this) {
    is TrailRequest.Tag -> tag.replace('_', ' ')
    is TrailRequest.Creator -> creator.displayName
    is TrailRequest.Similar -> "similar posts"
    is TrailRequest.LibrarySimilar -> "similar saved posts"
}
