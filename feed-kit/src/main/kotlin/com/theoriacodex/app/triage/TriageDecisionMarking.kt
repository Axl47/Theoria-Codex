package com.theoriacodex.app.triage

import com.theoriacodex.data.repository.LeftUnfiledStore
import com.theoriacodex.app.codex.leftUnfiledKey
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun markDecidedPosts(scope: CoroutineScope, mark: suspend (Set<PostId>) -> Unit): (TriageDecisionEvent) -> Unit =
    { event -> if (event is TriageDecisionEvent.Decided) scope.launch { runCatchingPreservingCancellation { mark(setOf(event.decision.post.id)) } } }

fun leaveSkippedUnfiled(scope: CoroutineScope, turn: Mutex, likesCodexId: String, store: LeftUnfiledStore): (TriageDecisionEvent) -> Unit {
    val added = mutableSetOf<String>()
    return { event ->
        val decision = event.decision
        if (decision is TriageDecision.Skipped) {
            val key = leftUnfiledKey(likesCodexId, decision.post.id)
            scope.launch {
                turn.withLock {
                    runCatchingPreservingCancellation {
                        store.updateLeftUnfiled { left ->
                            if (event is TriageDecisionEvent.Decided) {
                                if (key !in left) added += key
                                left + key
                            } else if (added.remove(key)) {
                                left - key
                            } else {
                                left
                            }
                        }
                    }
                }
            }
        }
    }
}

suspend fun leftUnfiledAfterSwipes(turn: Mutex, store: LeftUnfiledStore): Set<String> =
    turn.withLock { store.observeLeftUnfiled().first() }
