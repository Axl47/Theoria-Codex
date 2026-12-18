package com.theoriacodex.domain.testing

import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchOrchestrator
import kotlin.coroutines.EmptyCoroutineContext

class FakeRegistry(
    adapters: Collection<SourceAdapter>,
    private val sources: Set<SourceKey> = adapters.mapTo(mutableSetOf(), SourceAdapter::sourceKey),
    orchestrator: (Map<SourceKey, SourceAdapter>) -> UnifiedSearchOrchestrator = { UnifiedSearchOrchestrator(it, providerContext = EmptyCoroutineContext) },
) : SourceAdapterRegistry {
    constructor(vararg adapters: SourceAdapter) : this(adapters.toList())

    private val bySource = adapters.associateBy(SourceAdapter::sourceKey)
    private val orchestrator by lazy { orchestrator(bySource) }

    override fun availableSources(): Set<SourceKey> = sources

    override fun adapterFor(sourceKey: SourceKey): SourceAdapter? = bySource[sourceKey]

    override fun unifiedOrchestrator(): UnifiedSearchOrchestrator = orchestrator
}
