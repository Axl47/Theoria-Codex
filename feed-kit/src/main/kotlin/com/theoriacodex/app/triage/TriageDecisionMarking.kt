package com.theoriacodex.app.triage

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

fun markDecidedPosts(scope: CoroutineScope, mark: suspend (Collection<Post>) -> Unit): (TriageDecisionEvent) -> Unit =
    { event -> if (event is TriageDecisionEvent.Decided) scope.launch { runCatchingPreservingCancellation { mark(listOf(event.decision.post)) } } }
