package com.theoriacodex.app.triage

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

fun markDecidedPosts(scope: CoroutineScope, mark: suspend (Set<PostId>) -> Unit): (TriageDecisionEvent) -> Unit =
    { event -> if (event is TriageDecisionEvent.Decided) scope.launch { runCatchingPreservingCancellation { mark(setOf(event.decision.post.id)) } } }
