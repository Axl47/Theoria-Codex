package com.theoriacodex.domain.orchestration

import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import kotlin.coroutines.EmptyCoroutineContext

internal fun testOrchestrator(
    adaptersBySource: Map<SourceKey, SourceAdapter> = emptyMap(),
    sourceTimeoutMs: Long = 15_000L,
    clock: () -> Long = System::currentTimeMillis,
    keptByMedia: (List<Post>, Query) -> List<Post> = { posts, _ -> posts },
) = UnifiedSearchOrchestrator(adaptersBySource, sourceTimeoutMs, EmptyCoroutineContext, keptByMedia = keptByMedia, clock = clock)
