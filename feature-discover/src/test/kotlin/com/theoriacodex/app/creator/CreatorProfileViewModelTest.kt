package com.theoriacodex.app.creator

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.loadedPosts
import com.theoriacodex.app.related.requestOrNull
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.app.creator.state.CreatorEffect
import com.theoriacodex.app.creator.state.CreatorFailureReason
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CreatorProfile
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
    fun `a linked group restored after process death reopens as the group with one load`() = runTest {
        val group = listOf(creator(SourceKey.PIXIV, "pixiv-user"), creator(SourceKey.IWARA, "iwara-user"))
        val savedState = SavedStateHandle()
        val before = CreatorProfileViewModel(FakeCreatorRouteEngine(), savedState, coroutineScope = this)
        before.onAction(CreatorAction.OpenCreator(group.first(), members = group))
        advanceUntilIdle()

        val engine = FakeCreatorRouteEngine()
        val restored = CreatorProfileViewModel(engine, savedState, coroutineScope = this)
        advanceUntilIdle()

        assertEquals(group.first(), restored.state.value.creator)
        assertEquals(group, restored.state.value.members)
        assertEquals(group.toSet(), engine.openedCreators.toSet())
        assertEquals(group.size, engine.openedCreators.size)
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
    fun `the Viewer reads which copies each creator card stands for, so viewing a card clears every copy (ADR 0248)`() = runTest {
        val card = testPost(sourcePostId = "card").copy(contentHash = FILE)
        val copy = testPost(sourcePostId = "copy").copy(contentHash = FILE)
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(card, copy) }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), coroutineScope = this)

        viewModel.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "artist")))
        advanceUntilIdle()

        assertEquals(listOf(card), viewModel.viewerFeed.results)
        assertEquals(setOf(copy.id), viewModel.viewerFeed.copies[card.id])
    }

    @Test
    fun `liking a related copy of an upload adds no second card, and resolving a folded copy updates it (ADR 0077, 0248)`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val card = testPost(sourcePostId = "card").copy(contentHash = FILE)
        val copy = testPost(sourcePostId = "copy").copy(contentHash = FILE)
        val engine = FakeCreatorRouteEngine().apply { openResults = listOf(seed, card) }
        val viewModel = CreatorProfileViewModel(engine, SavedStateHandle(), this, CreatorRelatedLoader { listOf(copy) })
        viewModel.onAction(CreatorAction.OpenCreator(creator(SourceKey.PIXIV, "artist")))
        advanceUntilIdle()
        viewModel.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        advanceUntilIdle()

        viewModel.related.onLikeCommitted(copy, LikeToggleOutcome.LIKED)
        advanceUntilIdle()
        viewModel.rememberResolvedPost(copy.copy(title = "Resolved"))

        assertEquals(listOf(seed, card), viewModel.state.value.results)
        assertEquals("Resolved", viewModel.state.value.cards.folded.single().title)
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
        assertEquals(encodeCreatorNavigationIdentity(replacement), savedState.get<List<String>>(CreatorProfileViewModel.KEY_CREATOR))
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

    private fun savedCreator(creator: CreatorProfile): SavedStateHandle =
        SavedStateHandle(mapOf(CreatorProfileViewModel.KEY_CREATOR to ArrayList(encodeCreatorNavigationIdentity(creator))))

    private companion object {
        const val FILE = "0123456789abcdef0123456789abcdef"
    }
}
