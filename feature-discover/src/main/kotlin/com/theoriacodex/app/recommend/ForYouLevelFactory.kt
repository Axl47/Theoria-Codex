package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.HideRules
import com.theoriacodex.app.triage.TriageDecisionEvent
import com.theoriacodex.app.triage.TriageDeck
import com.theoriacodex.app.triage.TriageFeed
import com.theoriacodex.app.triage.TriageFeedSnapshot
import com.theoriacodex.app.triage.hiddenBy
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job

internal class ForYouLevelFactory(
    private val wiring: ForYouDeckWiring,
    private val hideRules: StateFlow<HideRules>,
    private val parent: CoroutineContext,
    private val onResolved: () -> Unit,
) {
    fun level(
        id: String,
        label: String,
        fork: TrailRequest?,
        query: Query?,
        source: TriageFeed,
        pageAhead: Int = TRAIL_PAGE_AHEAD,
        scope: CoroutineScope = levelScope(),
        lead: Post? = null,
        onDecision: (TriageDecisionEvent) -> Unit,
    ): ForYouLevel {
        val resolved = MutableStateFlow(emptyMap<PostId, Post>())
        val fuller = combine(source.snapshots, resolved) { snapshot, fuller ->
            if (fuller.isEmpty()) snapshot else snapshot.copy(posts = snapshot.posts.map { fuller[it.id] ?: it })
        }
        val feed = combine(fuller, hideRules, wiring.pictures.library) { snapshot, hidden, _ ->
            snapshot.copy(posts = snapshot.posts.filterNot { it.hiddenBy(hidden, wiring.pictures) })
        }.stateIn(scope, SharingStarted.Eagerly, LOADING_FEED)
        val shared = paging(feed, source, fork)
        val deck = TriageDeck(
            scope, paging(fuller, source, fork), wiring.actions, wiring.quickSave, query, fromForYou = true, wiring.writeScope,
            pageAhead = pageAhead, onDecision = onDecision, ownerHidden = hideRules, pictures = wiring.pictures, lead = lead,
        )
        return ForYouLevel(id, label, fork, query, deck, feed, shared, scope, { resolved.value }) { post ->
            resolved.update { it + (post.id to post) }
            onResolved()
        }
    }

    private fun paging(snapshots: Flow<TriageFeedSnapshot>, source: TriageFeed, fork: TrailRequest?) = object : TriageFeed {
        override val snapshots = snapshots
        override val ofCreator = fork is TrailRequest.Creator
        override fun loadNextPage() = source.loadNextPage()
        override fun retryPage() = source.retryPage()
    }

    fun levelScope(): CoroutineScope = CoroutineScope(parent + SupervisorJob(parent.job))

    private companion object {
        const val TRAIL_PAGE_AHEAD = 5
    }
}
