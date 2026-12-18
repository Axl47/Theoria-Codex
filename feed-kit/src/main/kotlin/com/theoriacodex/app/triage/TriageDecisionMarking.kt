package com.theoriacodex.app.triage

import com.theoriacodex.data.repository.LeftUnfiledStore
import com.theoriacodex.app.codex.leftUnfiledKey
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

fun markDecidedPosts(scope: CoroutineScope, mark: suspend (Set<PostId>) -> Unit): (TriageDecisionEvent) -> Unit =
    { event -> if (event is TriageDecisionEvent.Decided) scope.launch { runCatchingPreservingCancellation { mark(setOf(event.decision.post.id)) } } }

fun leaveSkippedUnfiled(scope: CoroutineScope, likesCodexId: String, store: LeftUnfiledStore): (TriageDecisionEvent) -> Unit {
    var earlier: Job? = null
    return { event ->
        val decision = event.decision
        if (decision is TriageDecision.Skipped) {
            val key = leftUnfiledKey(likesCodexId, decision.post.id)
            val previous = earlier
            earlier = scope.launch {
                previous?.join()
                runCatchingPreservingCancellation {
                    store.updateLeftUnfiled { left -> if (event is TriageDecisionEvent.Decided) left + key else left - key }
                }
            }
        }
    }
}
