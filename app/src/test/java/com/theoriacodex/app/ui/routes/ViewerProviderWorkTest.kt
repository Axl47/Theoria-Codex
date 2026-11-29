package com.theoriacodex.app.ui.routes

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.search.testSearchCoordinator
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.app.source.PostResolutionFlights
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlin.coroutines.ContinuationInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerProviderWorkTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `long Codex launch normalizes posts outside the route thread and preserves selection`() = runTest {
        val post = testPost(SourceKey.PIXIV, "gallery")
        val graph = JourneyAppContainer(
            ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), this,
        )
        try {
            graph.awaitReady()
            val routeThread = Thread.currentThread()
            var visited = 0
            val posts = object : AbstractList<Post>() {
                override val size = 2_000
                override fun get(index: Int): Post {
                    assertNotSame(routeThread, Thread.currentThread())
                    visited += 1
                    return post.copy(id = post.id.copy(sourcePostId = "gallery-$index"))
                }
            }
            val workflow = ViewerRouteWorkflow(
                graph.data, this, graph.sources, { null },
                offlineMedia = graph.features.offlineMedia,
            )

            val prepared = workflow.preparePostsForLaunch(
                posts, ViewerLaunchContext("codex:long", 1_500, ViewerStreamSource.CODEX, 0),
            )

            assertEquals(2_000, visited)
            assertEquals(2_000, prepared.size)
            assertEquals("gallery-1500", prepared[1_500].id.sourcePostId)
            assertEquals("gallery-1999", prepared.last().id.sourcePostId)
            assertTrue(graph.registry.resolveRequests.isEmpty())
            assertSame(routeThread, Thread.currentThread())
        } finally {
            graph.shutdown()
        }
    }

    @Test
    fun `cancelled launch stops normalizing a long Codex before visiting the rest`() = runTest {
        val post = testPost(SourceKey.PIXIV, "gallery")
        val graph = JourneyAppContainer(
            ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), this,
        )
        try {
            graph.awaitReady()
            lateinit var preparation: Job
            var visited = 0
            val posts = object : AbstractList<Post>() {
                override val size = 2_000
                override fun get(index: Int): Post {
                    visited += 1
                    if (index == 10) preparation.cancel()
                    return post
                }
            }
            val workflow = ViewerRouteWorkflow(
                graph.data, this, graph.sources, { null },
                offlineMedia = graph.features.offlineMedia,
                providerDispatcher = StandardTestDispatcher(testScheduler),
            )
            preparation = launch {
                workflow.preparePostsForLaunch(
                    posts, ViewerLaunchContext("codex:long", 0, ViewerStreamSource.CODEX, 0),
                )
                error("A cancelled launch must not return a prepared session")
            }
            preparation.join()

            assertTrue(preparation.isCancelled)
            assertTrue("Cancellation must stop before traversing the entire Codex", visited < posts.size)
            assertTrue(graph.registry.resolveRequests.isEmpty())
        } finally {
            graph.shutdown()
        }
    }

    @Test
    fun `resolution and recovery parse outside route dispatcher and cancel with the caller`() = runTest {
        val post = testPost(SourceKey.GELBOORU, "animated")
        val graph = JourneyAppContainer(
            ApplicationProvider.getApplicationContext(), temporary.newFolder(),
            mapOf(SourceKey.GELBOORU to listOf(post)), this,
        )
        try {
            graph.awaitReady()
            val dispatchers = mutableListOf<ContinuationInterceptor?>()
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            var suspendResolution = false
            val delegate = requireNotNull(graph.sources.registry.adapterFor(SourceKey.GELBOORU))
            val adapter = object : SourceAdapter by delegate {
                override suspend fun resolvePost(id: PostId) = post.also {
                    dispatchers += currentCoroutineContext()[ContinuationInterceptor]
                    if (suspendResolution) {
                        started.complete(Unit)
                        try { awaitCancellation() } finally { cancelled.complete(Unit) }
                    }
                }
            }
            val registry = object : SourceAdapterRegistry by graph.sources.registry {
                override fun adapterFor(sourceKey: SourceKey) = adapter.takeIf { sourceKey == SourceKey.GELBOORU }
            }
            val workflow = ViewerRouteWorkflow(
                graph.data, this, graph.sources.copy(registry = registry), { null }, graph.features.offlineMedia,
            )
            val callerDispatcher = currentCoroutineContext()[ContinuationInterceptor]
            assertEquals(post, workflow.resolvePost(post.id, ViewerStreamSource.RELATED))
            assertEquals(post, workflow.recoverMedia(post, post.preview, ViewerStreamSource.RELATED))
            assertEquals(2, dispatchers.size)
            dispatchers.forEach { assertSame(Dispatchers.Default, it) }
            assertSame(callerDispatcher, currentCoroutineContext()[ContinuationInterceptor])
            assertEquals(null, workflow.recoverMedia(post, post.preview, ViewerStreamSource.RELATED) { false })

            suspendResolution = true
            val job = launch { workflow.resolvePost(post.id, ViewerStreamSource.RELATED) }
            started.await()
            job.cancel()
            cancelled.await()
            job.join()
        } finally {
            graph.shutdown()
        }
    }

    @Test
    fun `feed and Viewer resolving one post at once send a single request while recovery stays fresh`() = runTest {
        val post = testPost(SourceKey.GELBOORU, "shared")
        val graph = JourneyAppContainer(
            ApplicationProvider.getApplicationContext(), temporary.newFolder(),
            mapOf(SourceKey.GELBOORU to listOf(post)), this,
        )
        try {
            graph.awaitReady()
            val release = CompletableDeferred<Unit>()
            var requests = 0
            val delegate = requireNotNull(graph.sources.registry.adapterFor(SourceKey.GELBOORU))
            val adapter = object : SourceAdapter by delegate {
                override suspend fun resolvePost(id: PostId): Post {
                    if (++requests == 1) release.await()
                    return post
                }
            }
            val registry = object : SourceAdapterRegistry by graph.sources.registry {
                override fun adapterFor(sourceKey: SourceKey) = adapter.takeIf { sourceKey == SourceKey.GELBOORU }
            }
            val viewerAsked = CompletableDeferred<Unit>()
            val viewerRegistry = object : SourceAdapterRegistry by registry {
                override fun adapterFor(sourceKey: SourceKey) = registry.adapterFor(sourceKey).also { viewerAsked.complete(Unit) }
            }
            val sources = graph.sources.copy(registry = viewerRegistry)
            val feed = testSearchCoordinator(registry, postResolutions = sources.postResolutions)
            val workflow = ViewerRouteWorkflow(
                graph.data, this, sources, { null }, graph.features.offlineMedia,
                providerDispatcher = StandardTestDispatcher(testScheduler),
            )

            val fromFeed = async { feed.resolvePostForSearch(post.id, "query") }
            val fromViewer = async { workflow.resolvePost(post.id, ViewerStreamSource.RELATED) }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!viewerAsked.isCompleted) {
                assertTrue("Timed out waiting for Viewer to request the post from the provider", System.nanoTime() < deadline)
                runCurrent()
                Thread.yield()
            }
            runCurrent()
            assertEquals(1, requests)
            val recovered = async { workflow.recoverMedia(post, post.preview, ViewerStreamSource.RELATED) }
            runCurrent()
            assertEquals(2, requests)

            release.complete(Unit)
            assertEquals(post, fromFeed.await())
            assertEquals(post, fromViewer.await())
            assertEquals(post, recovered.await())
            assertEquals(2, requests)
        } finally {
            graph.shutdown()
        }
    }

    @Test
    fun `a stand-in clip opens on the full video when it resolves in time, joins a press, and a failed open forgets it (ADR 0229)`() = runTest {
        val listing = testPost(SourceKey.RULE34VIDEO, "kvs").copy(
            full = null, media = listOf(ImageRef("https://cdn.test/preview.mp4", null, "video/mp4")),
        )
        val full = listing.copy(media = listOf(ImageRef("https://cdn.test/full.mp4", null, "video/mp4")))
        val graph = JourneyAppContainer(
            ApplicationProvider.getApplicationContext(), temporary.newFolder(), mapOf(SourceKey.GELBOORU to emptyList()), this,
        )
        try {
            graph.awaitReady()
            val gate = CompletableDeferred<Unit>()
            var requests = 0
            val delegate = requireNotNull(graph.sources.registry.adapterFor(SourceKey.GELBOORU))
            val adapter = object : SourceAdapter by delegate {
                override val sourceKey = SourceKey.RULE34VIDEO
                override suspend fun resolvePost(id: PostId): Post { requests++; gate.await(); return full }
            }
            val registry = object : SourceAdapterRegistry by graph.sources.registry {
                override fun adapterFor(sourceKey: SourceKey) = adapter.takeIf { sourceKey == SourceKey.RULE34VIDEO }
            }
            val flights = PostResolutionFlights(credentialScope = { "signed-out" })
            val workflow = ViewerRouteWorkflow(
                graph.data, this, graph.sources.copy(registry = registry, postResolutions = flights), { null },
                graph.features.offlineMedia, providerDispatcher = StandardTestDispatcher(testScheduler),
            )

            val launch = ViewerLaunchContext("q", 0, ViewerStreamSource.SEARCH, 0)
            val slow = async { workflow.preparePostsForLaunch(listOf(listing), launch) }
            advanceTimeBy(VIEWER_LAUNCH_JOIN_MS + 1)
            assertEquals("https://cdn.test/preview.mp4", slow.await().single().media.single().url)
            gate.complete(Unit)
            runCurrent()
            assertEquals("https://cdn.test/full.mp4", workflow.preparePostsForLaunch(listOf(listing), launch).single().media.single().url)
            workflow.recoverMedia(full, full.media.single(), ViewerStreamSource.SEARCH)
            assertEquals(null, flights.cached(listing.id))

            val beforePress = requests
            val again = CompletableDeferred<Unit>()
            val pressed = object : SourceAdapter by adapter {
                override suspend fun resolvePost(id: PostId): Post { requests++; again.await(); return full }
            }
            backgroundScope.launch { flights.resolveWithin(listing.id, waitMs = 15_000, backgroundScope) { pressed.resolvePost(listing.id) } }
            runCurrent()
            val opened = async { workflow.preparePostsForLaunch(listOf(listing), launch) }
            runCurrent()
            again.complete(Unit)
            assertEquals("https://cdn.test/full.mp4", opened.await().single().media.single().url)
            assertEquals(beforePress + 1, requests)
        } finally {
            graph.shutdown()
        }
    }
}

private const val VIEWER_LAUNCH_JOIN_MS = 400L
