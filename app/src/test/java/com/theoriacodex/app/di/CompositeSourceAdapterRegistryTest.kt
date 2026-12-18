package com.theoriacodex.app.di

import com.theoriacodex.app.search.SearchCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.theoriacodex.app.search.testSearchCoordinator
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.domain.testing.FakeSourceAdapter

@OptIn(ExperimentalCoroutinesApi::class)
class CompositeSourceAdapterRegistryTest {
    @Test
    fun `capability changes preserve registry coordinator and orchestrator identity`() {
        val pixiv = FakeSourceAdapter(SourceKey.PIXIV)
        val rule34 = FakeSourceAdapter(SourceKey.RULE34XXX)
        val delegate = FakeRegistry(pixiv, rule34)
        val capabilities = MutableStateFlow(setOf(SourceKey.PIXIV))
        val registry = CompositeSourceAdapterRegistry(delegate, capabilities, noCustomSites)
        val coordinator = testSearchCoordinator(registry)
        val orchestrator = registry.unifiedOrchestrator()

        assertEquals(listOf(SourceKey.PIXIV), coordinator.availableSources)
        assertNull(registry.adapterFor(SourceKey.RULE34XXX))

        capabilities.value = setOf(SourceKey.PIXIV, SourceKey.RULE34XXX)

        assertEquals(setOf(SourceKey.PIXIV, SourceKey.RULE34XXX), registry.availableSources())
        assertEquals(listOf(SourceKey.PIXIV, SourceKey.RULE34XXX), coordinator.availableSources)
        assertSame(rule34, registry.adapterFor(SourceKey.RULE34XXX))
        assertSame(orchestrator, registry.unifiedOrchestrator())
    }

    @Test
    fun `capability state cannot expose an adapter absent from the delegate`() {
        val pixiv = FakeSourceAdapter(SourceKey.PIXIV)
        val delegate = FakeRegistry(pixiv)
        val registry = CompositeSourceAdapterRegistry(
            potentialBuiltIns = delegate,
            availableBuiltIns = MutableStateFlow(setOf(SourceKey.PIXIV, SourceKey.RULE34XXX)),
            custom = noCustomSites,
        )

        assertEquals(setOf(SourceKey.PIXIV), registry.availableSources())
        assertNull(registry.adapterFor(SourceKey.RULE34XXX))
    }

    @Test
    fun `search initialization is idempotent and returns immutable persisted state`() = runTest {
        val pixiv = FakeSourceAdapter(SourceKey.PIXIV)
        val registry = FakeRegistry(pixiv)
        val coordinator = testSearchCoordinator(registry)

        val first = coordinator.initializeRoute()
        val second = coordinator.initializeRoute()

        assertEquals(first, second)
        assertEquals(QueryMode.Unified, second.query.mode)
        assertEquals(listOf(SourceKey.PIXIV), second.availableSources)
    }

    @Test
    fun `capability removal normalizes the active search's sources without reconstruction`() = runTest {
        val pixiv = FakeSourceAdapter(SourceKey.PIXIV)
        val rule34 = FakeSourceAdapter(SourceKey.RULE34XXX)
        val capabilities = MutableStateFlow(setOf(SourceKey.PIXIV, SourceKey.RULE34XXX))
        val registry = CompositeSourceAdapterRegistry(
            potentialBuiltIns = FakeRegistry(pixiv, rule34),
            availableBuiltIns = capabilities,
            custom = noCustomSites,
        )
        val search = testSearchCoordinator(registry)
        search.initializeRoute()

        capabilities.value = setOf(SourceKey.PIXIV)

        assertEquals(listOf(SourceKey.PIXIV), search.availableSources)
    }
}

private val noCustomSites = MutableStateFlow(CustomSourceSnapshot.EMPTY)
