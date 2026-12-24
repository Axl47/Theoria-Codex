package com.theoriacodex.app.related

import com.theoriacodex.app.search.NoOpTagSuggestionStore
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.RelatedPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlin.coroutines.ContinuationInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.domain.testing.FakeSourceAdapter

class RelatedPostsLoaderTest {
    private fun loader(adapter: SourceAdapter) = FakeRegistry(adapter).let { registry ->
        RelatedPostsLoader(registry, TagCountCoordinator(registry, NoOpTagSuggestionStore))
    }

    @Test
    fun `Pixiv candidates survive existing feed matches before the six card shelf limit`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val alreadyVisible = (0..5).map { testPost(sourcePostId = "existing-$it") }
        val fresh = (0..7).map { testPost(sourcePostId = "fresh-$it") }
        val loader = loader(FakeRelatedAdapter(alreadyVisible + fresh))
        val loading = RelatedPostsUiState.Idle.begin(seed, 0, 1)
        val loaded = loading.complete(loading.request, loader.load(seed), alreadyVisible.mapTo(mutableSetOf(), Post::id))
        assertEquals(fresh.take(6), loaded.loadedPosts)
    }

    @Test
    fun `provider parsing runs off the route dispatcher and retains parent cancellation`() = runTest {
        val started = CompletableDeferred<ContinuationInterceptor?>()
        val cancelled = CompletableDeferred<Unit>()
        val adapter = FakeRelatedAdapter(emptyList()) {
            started.complete(currentCoroutineContext()[ContinuationInterceptor])
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val job = launch { loader(adapter).load(testPost(sourcePostId = "seed")) }
        assertSame(Dispatchers.Default, started.await())
        job.cancel()
        cancelled.await()
        job.join()
    }

    @Test
    fun `loader derives support from adapter and publishes bounded same source unique posts`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val candidates = buildList {
            add(testPost(sourcePostId = "seed"))
            add(testPost(sourcePostId = "one"))
            add(testPost(sourcePostId = "one"))
            add(testPost(source = SourceKey.GELBOORU, sourcePostId = "cross"))
            repeat(40) { index -> add(testPost(sourcePostId = "item-$index")) }
        }
        val adapter = FakeRelatedAdapter(candidates)
        val loader = loader(adapter)

        val posts = loader.load(seed)

        assertTrue(loader.supports(SourceKey.PIXIV))
        assertFalse(loader.supports(SourceKey.GELBOORU))
        assertEquals(30, posts.size)
        assertEquals(listOf("one") + (0..28).map { "item-$it" }, posts.map { it.id.sourcePostId })
    }
}

private class FakeRelatedAdapter(
    private val related: List<Post>,
    private val onLoad: suspend () -> Unit = {},
) : SourceAdapter by FakeSourceAdapter(SourceKey.PIXIV), RelatedPostsSourceAdapter {
    override suspend fun relatedPosts(seed: PostId, limit: Int): List<Post> {
        onLoad()
        return related
    }
}
