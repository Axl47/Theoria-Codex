package com.theoriacodex.app.creator

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.loadedPosts
import com.theoriacodex.app.related.requestOrNull
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.app.creator.state.CreatorEffect
import com.theoriacodex.app.creator.state.CreatorFailureReason
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.routes.ViewerRelatedShelves
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CreatorProfileViewModelTest {
    @Test
    fun `saved creator inputs reconstruct route and load first page`() = runTest {
        val creator = creator(SourceKey.IWARA, "iwara-user")
        val savedState = savedCreator(creator)
        val engine = FakeCreatorRouteEngine().apply {
            openResults = listOf(testPost(source = SourceKey.IWARA, sourcePostId = "video"))
        }

        val viewModel = CreatorProfileViewModel(engine, savedState, coroutineScope = this)
        advanceUntilIdle()

        assertEquals(listOf(creator), engine.openedCreators)
        assertEquals(creator, viewModel.state.value.creator)
        assertEquals(listOf("video"), viewModel.state.value.results.map { it.id.sourcePostId })
    }

    @Test
    fun `opening a followed creator snapshots the seen ids it had before the page loaded`() = runTest {
        val creator = creator(SourceKey.PIXIV, "followed")
        val gate = CompletableDeferred<Unit>()
        val engine = FakeCreatorRouteEngine().apply {
            seen = setOf("old")
            seenGate = gate
            openResults = listOf(testPost(sourcePostId = "new"), testPost(sourcePostId = "old"))
        }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)
        viewModel.onAction(CreatorAction.OpenCreator(creator))
        advanceUntilIdle()
        assertEquals(listOf("new", "old"), viewModel.state.value.results.map { it.id.sourcePostId })

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(CreatorSeenSnapshot(creator, setOf("old")), viewModel.seenAtOpen.value)
    }

    @Test
    fun `opening a replacement creator owns new identity and saved inputs`() = runTest {
        val first = creator(SourceKey.PIXIV, "first")
        val replacement = creator(SourceKey.IWARA, "second")
        val savedState = SavedStateHandle()
        val engine = FakeCreatorRouteEngine()
        val viewModel = CreatorProfileViewModel(engine, savedState, coroutineScope = this)

        viewModel.onAction(CreatorAction.OpenCreator(first))
        advanceUntilIdle()
        engine.openResults = listOf(testPost(source = SourceKey.IWARA, sourcePostId = "new"))
        viewModel.onAction(CreatorAction.OpenCreator(replacement))
        advanceUntilIdle()

        assertEquals(replacement, viewModel.state.value.creator)
        assertEquals(listOf("new"), viewModel.state.value.results.map { it.id.sourcePostId })
        assertEquals(SourceKey.IWARA.id, savedState.get<String>(CreatorProfileViewModel.KEY_SOURCE))
        assertEquals("second", savedState.get<String>(CreatorProfileViewModel.KEY_PROFILE_ID))
    }

    @Test
    fun `capability loss clears results and surfaces unsupported source`() = runTest {
        val creator = creator(SourceKey.PIXIV, "creator")
        val engine = FakeCreatorRouteEngine().apply {
            openResults = listOf(testPost(sourcePostId = "first"))
        }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)
        viewModel.onAction(CreatorAction.OpenCreator(creator))
        advanceUntilIdle()

        engine.capabilityAvailable = false
        viewModel.onSourceAvailabilityChanged()

        assertTrue(viewModel.state.value.results.isEmpty())
        assertEquals(CreatorFailureReason.UNSUPPORTED_SOURCE, viewModel.state.value.failureReason)
        assertFalse(viewModel.state.value.isRefreshing)
    }

    @Test
    fun `a linked page reloads once when its supported members change (ADR 0251)`() = runTest {
        val pixiv = creator(SourceKey.PIXIV, "one")
        val iwara = creator(SourceKey.IWARA, "two")
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(testPost(sourcePostId = "first")) }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)
        viewModel.onAction(CreatorAction.OpenCreator(pixiv, members = listOf(pixiv, iwara)))
        advanceUntilIdle()
        viewModel.onSourceAvailabilityChanged()
        advanceUntilIdle()
        assertEquals(2, engine.openedCreators.size)

        engine.supportedSources = setOf(SourceKey.PIXIV)
        viewModel.onSourceAvailabilityChanged()
        advanceUntilIdle()
        assertEquals(3, engine.openedCreators.size)
        assertEquals(setOf(iwara.followKey()), viewModel.state.value.failedMembers)
        viewModel.onSourceAvailabilityChanged()
        advanceUntilIdle()
        assertEquals(3, engine.openedCreators.size)
    }

    @Test
    fun `a source change during a linked refresh replaces that refresh (ADR 0251)`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val pixiv = creator(SourceKey.PIXIV, "one")
        val iwara = creator(SourceKey.IWARA, "two")
        val engine = FakeCreatorRouteEngine().apply {
            supportedSources = setOf(SourceKey.PIXIV)
            firstOpenStarted = started
            firstOpenRelease = release
            firstOpenResults = listOf(testPost(sourcePostId = "stale"))
            openResults = listOf(testPost(sourcePostId = "fresh"))
        }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)
        viewModel.onAction(CreatorAction.OpenCreator(pixiv, members = listOf(pixiv, iwara)))
        runCurrent()
        started.await()
        engine.supportedSources = setOf(SourceKey.PIXIV, SourceKey.IWARA)
        viewModel.onSourceAvailabilityChanged()
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), viewModel.state.value.failedMembers)
        assertEquals(setOf(pixiv, iwara), engine.openedCreators.toSet())
        assertFalse(viewModel.state.value.isRefreshing)
    }

    @Test
    fun `unchanged capability observation does not cancel initial creator load`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val creator = creator(SourceKey.PIXIV, "creator")
        val engine = FakeCreatorRouteEngine().apply {
            firstOpenStarted = started
            firstOpenRelease = release
            firstOpenResults = listOf(testPost(sourcePostId = "loaded"))
        }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)

        viewModel.onAction(CreatorAction.OpenCreator(creator))
        runCurrent()
        started.await()
        viewModel.onSourceAvailabilityChanged()
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("loaded"), viewModel.state.value.results.map { it.id.sourcePostId })
        assertFalse(viewModel.state.value.isRefreshing)
    }

    @Test
    fun `creator replacement cancels old owner and rejects late completion`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = creator(SourceKey.PIXIV, "first")
        val replacement = creator(SourceKey.IWARA, "replacement")
        val engine = FakeCreatorRouteEngine().apply {
            firstOpenStarted = started
            firstOpenRelease = release
            firstOpenResults = listOf(testPost(sourcePostId = "stale"))
            openResults = listOf(testPost(source = SourceKey.IWARA, sourcePostId = "fresh"))
        }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)

        viewModel.onAction(CreatorAction.OpenCreator(first))
        runCurrent()
        started.await()
        viewModel.onAction(CreatorAction.OpenCreator(replacement))
        runCurrent()
        assertEquals(listOf("fresh"), viewModel.state.value.results.map { it.id.sourcePostId })

        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(replacement, viewModel.state.value.creator)
        assertEquals(listOf("fresh"), viewModel.state.value.results.map { it.id.sourcePostId })
    }

    @Test
    fun `paging failure retries the exact continuation`() = runTest {
        val first = testPost(sourcePostId = "first")
        val engine = FakeCreatorRouteEngine().apply {
            openResults = listOf(first)
            openCanLoadMore = true
            pageError = "page failed"
        }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)
        viewModel.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()

        viewModel.onAction(CreatorAction.LoadNextPage)
        advanceUntilIdle()

        assertEquals(listOf(first), viewModel.state.value.results)
        assertEquals("page failed", viewModel.state.value.errorMessage)
        assertFalse(viewModel.state.value.isPaging)
        assertTrue(viewModel.state.value.canLoadMore)
        viewModel.onAction(CreatorAction.LoadNextPage)
        advanceUntilIdle()
        assertEquals(listOf("next"), engine.pageTokens)
        engine.pageError = null
        engine.pageResults = listOf(first, testPost(sourcePostId = "next"))
        viewModel.onAction(CreatorAction.RetryPage)
        advanceUntilIdle()
        assertEquals(listOf("next", "next"), engine.pageTokens)
        assertEquals(listOf("first", "next"), viewModel.state.value.results.map { it.id.sourcePostId })
        assertNull(viewModel.state.value.errorMessage)
        assertFalse(viewModel.state.value.canLoadMore)
    }

    @Test
    fun `reconnecting retries a first page that failed while offline`() = runTest {
        val first = testPost(sourcePostId = "first")
        val engine = FakeCreatorRouteEngine().apply { openError = "no connection" }
        val returned = CompletableDeferred<Unit>()
        val viewModel = CreatorProfileViewModel(
            engine, SavedStateHandle(), coroutineScope = this,
            reconnections = flow { returned.await(); emit(Unit) },
        )
        viewModel.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()
        assertEquals("no connection", viewModel.state.value.errorMessage)

        engine.openError = null
        engine.openResults = listOf(first)
        returned.complete(Unit)
        advanceUntilIdle()

        assertNull(viewModel.state.value.errorMessage)
        assertEquals(listOf(first), viewModel.state.value.results)
    }

    @Test
    fun `viewer and back intents are buffered shell effects`() = runTest {
        val post = testPost(sourcePostId = "first")
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(post) }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)
        viewModel.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()

        val openEffect = async { viewModel.effects.first() }
        viewModel.onAction(CreatorAction.OpenResult(index = 0, scrollOffsetHint = 8))
        val open = openEffect.await() as CreatorEffect.OpenViewer
        assertEquals(listOf(post), open.posts)
        assertEquals(8, open.context.scrollOffsetHint)

        val backEffect = async { viewModel.effects.first() }
        viewModel.onAction(CreatorAction.Back)
        assertEquals(CreatorEffect.NavigateBack, backEffect.await())
    }

    @Test
    fun `committed likes load related posts and promotion preserves creator continuation`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val sibling = testPost(sourcePostId = "sibling")
        val engine = FakeCreatorRouteEngine().apply {
            openResults = listOf(seed)
            openCanLoadMore = true
        }
        val loader = CreatorRelatedLoader { listOf(seed, sibling) }
        val owner = CreatorProfileViewModel(engine, SavedStateHandle(), this, loader)
        owner.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()
        owner.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        advanceUntilIdle()

        assertEquals(listOf(seed), owner.state.value.results)
        assertEquals(listOf(sibling), owner.state.value.relatedPosts.loadedPosts)
        assertEquals(listOf(seed.id), loader.requests)
        val effect = async { owner.effects.first() }
        owner.onAction(CreatorAction.OpenRelatedResult(0, listOf(sibling)))
        val viewer = effect.await() as CreatorEffect.OpenViewer
        assertEquals(ViewerStreamSource.RELATED, viewer.context.streamSource)
        assertFalse(viewer.liveSearchBinding)
        assertEquals(listOf(sibling), viewer.posts)

        owner.related.onLikeCommitted(sibling, LikeToggleOutcome.LIKED)
        advanceUntilIdle()
        assertEquals(listOf(seed, sibling), owner.state.value.results)
        assertEquals("next", owner.state.value.nextPageToken)
        assertEquals(sibling.id, owner.state.value.relatedPosts.requestOrNull?.seed?.id)
        assertTrue(owner.state.value.relatedPosts.loadedPosts.isEmpty())
        owner.related.showPreviousPage()
        assertFalse(sibling in owner.state.value.relatedPosts.loadedPosts)
        owner.related.onLikeCommitted(sibling, LikeToggleOutcome.UNLIKED)
        assertEquals(RelatedPostsUiState.Idle, owner.state.value.relatedPosts)
    }

    @Test
    fun `the Viewer opens and dismisses the creator feed's related shelf, and ignores feeds without one`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(seed) }
        val owner = CreatorProfileViewModel(engine, SavedStateHandle(), this, CreatorRelatedLoader { listOf(testPost(sourcePostId = "similar")) })
        owner.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()
        val shelves = ViewerRelatedShelves { source -> owner.takeIf { it.streamSource == source } }

        listOf(ViewerStreamSource.SEARCH, ViewerStreamSource.FOR_YOU, ViewerStreamSource.CODEX).forEach { shelves.show(it, seed) }
        advanceUntilIdle()
        assertEquals(RelatedPostsUiState.Idle, owner.state.value.relatedPosts)
        shelves.show(ViewerStreamSource.CREATOR_PROFILE, seed)
        advanceUntilIdle()
        assertEquals(listOf("similar"), owner.state.value.relatedPosts.loadedPosts.map { it.id.sourcePostId })
        shelves.retry(ViewerStreamSource.CREATOR_PROFILE)
        shelves.dismiss(ViewerStreamSource.CREATOR_PROFILE)
        assertEquals(RelatedPostsUiState.Idle, owner.state.value.relatedPosts)
    }

    @Test
    fun `refresh and creator replacement cancel related loads and reject late results`() = runTest {
        for (replace in listOf(false, true)) {
            val seed = testPost(sourcePostId = "seed")
            val release = CompletableDeferred<Unit>()
            val engine = FakeCreatorRouteEngine().apply { openResults = listOf(seed) }
            val loader = CreatorRelatedLoader {
                withContext(NonCancellable) { release.await() }
                listOf(testPost(sourcePostId = "late"))
            }
            val owner = CreatorProfileViewModel(engine, SavedStateHandle(), this, loader)
            owner.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "first")))
            advanceUntilIdle()
            owner.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
            runCurrent()
            assertTrue(owner.state.value.relatedPosts is RelatedPostsUiState.Loading)
            owner.onAction(if (replace) {
                CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "second"))
            } else CreatorAction.Refresh)
            release.complete(Unit)
            advanceUntilIdle()
            assertEquals(RelatedPostsUiState.Idle, owner.state.value.relatedPosts)
        }
    }

    @Test
    fun `related failure retries and capability loss clears shelf while unsupported sources stay idle`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        var fail = true
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(seed) }
        val loader = CreatorRelatedLoader {
            if (fail) error("offline")
            emptyList()
        }
        val owner = CreatorProfileViewModel(engine, SavedStateHandle(), this, loader)
        owner.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "creator")))
        advanceUntilIdle()
        owner.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        advanceUntilIdle()
        assertTrue(owner.state.value.relatedPosts is RelatedPostsUiState.Failed)
        fail = false
        owner.related.retry()
        advanceUntilIdle()
        assertTrue(owner.state.value.relatedPosts is RelatedPostsUiState.Empty)
        engine.capabilityAvailable = false
        owner.onSourceAvailabilityChanged()
        assertEquals(RelatedPostsUiState.Idle, owner.state.value.relatedPosts)

        val unsupported = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)
        unsupported.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        assertEquals(RelatedPostsUiState.Idle, unsupported.state.value.relatedPosts)
    }

    private fun creator(source: SourceKey, profileId: String): CreatorProfile {
        return CreatorProfile(
            source = source,
            displayName = "Creator $profileId",
            profileId = profileId,
            profileUrl = "https://example.test/$profileId",
            uploadsQuery = profileId,
        )
    }

    private fun savedCreator(creator: CreatorProfile): SavedStateHandle {
        return SavedStateHandle(
            mapOf(
                CreatorProfileViewModel.KEY_SOURCE to creator.source.id,
                CreatorProfileViewModel.KEY_DISPLAY_NAME to creator.displayName,
                CreatorProfileViewModel.KEY_PROFILE_ID to creator.profileId,
                CreatorProfileViewModel.KEY_PROFILE_URL to creator.profileUrl,
                CreatorProfileViewModel.KEY_UPLOADS_QUERY to creator.uploadsQuery,
            )
        )
    }
}

private class FakeCreatorRouteEngine : CreatorRouteEngine {
    val openedCreators = mutableListOf<CreatorProfile>()
    val pageTokens = mutableListOf<String>()
    var openResults: List<Post> = emptyList()
    var openCanLoadMore = false
    var openError: String? = null
    var pageResults: List<Post> = emptyList()
    var pageError: String? = null
    var capabilityAvailable = true
    var supportedSources: Set<SourceKey>? = null
    var firstOpenStarted: CompletableDeferred<Unit>? = null
    var firstOpenRelease: CompletableDeferred<Unit>? = null
    var firstOpenResults: List<Post> = emptyList()

    override fun supports(creator: CreatorProfile): Boolean =
        capabilityAvailable && supportedSources?.contains(creator.source) != false

    override suspend fun load(creator: CreatorProfile, feed: AccountFeed, pageToken: String?): Page<Post> {
        if (pageToken != null) {
            pageTokens += pageToken
            pageError?.let { error(it) }
            return Page(pageResults, null)
        }
        openedCreators += creator
        openError?.let { error(it) }
        val started = firstOpenStarted
        val release = firstOpenRelease
        if (openedCreators.size == 1 && started != null && release != null) {
            withContext(NonCancellable) {
                started.complete(Unit)
                release.await()
            }
            return Page(firstOpenResults, null)
        }
        return Page(openResults, if (openCanLoadMore) "next" else null)
    }

    var seen: Set<String>? = null
    var seenGate: CompletableDeferred<Unit>? = null

    override suspend fun seenMarkKeys(members: List<CreatorProfile>): Set<String>? {
        seenGate?.await()
        return seen?.toSet()
    }

    override suspend fun resolvePost(postId: PostId): Post? = null
}

private class CreatorRelatedLoader(private val results: suspend () -> List<Post>) : RelatedPostsLoading {
    val requests = mutableListOf<PostId>()
    override fun supports(source: SourceKey): Boolean = source == SourceKey.PIXIV
    override suspend fun load(seed: PostId): List<Post> {
        requests += seed
        return results()
    }
}
