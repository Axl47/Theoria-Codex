package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.media.isAnimatedPost
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.loadedPosts
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouStillsTest {
    private val lanes = FakeForYouEngine(listOf("a", "b"))
    private val engine = object : ForYouRouteEngine by lanes {
        override suspend fun loadPage(continuation: FeedCursor, sources: Set<SourceKey>): UnifiedSearchResult =
            lanes.loadPage(continuation, sources).let { page -> page.copy(items = page.items.map(::alternating)) }

        override suspend fun rememberDeck(request: ForYouFeedRequest, posts: List<Post>) {
            remembered = posts
        }
    }
    private var remembered = emptyList<Post>()
    private val trails = FakeTrails()
    private val related = object : RelatedPostsLoading {
        override fun supports(source: SourceKey) = true
        override suspend fun load(seed: PostId): List<Post> = List(6) { alternating(testPost(DECK_SOURCE, "r-$it")) }
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun owner(media: ForYouMedia, grid: Boolean = false) =
        ForYouDeckViewModel(engine, deckWiring(writeScope, trails, related = related))
            .also { it.synchronize(deckEnvironment(grid = grid, media = media)) }

    private val ForYouDeckViewModel.top get() = levels.value.last()
    private val ForYouDeckViewModel.posts get() = top.feed.value.posts
    private val ForYouDeckViewModel.current get() = checkNotNull(top.deck.state.value.current)

    @Test fun `each media choice keeps only its members in the deck and the grid (ADR 0248)`() {
        listOf(false, true).forEach { grid ->
            val any = owner(ForYouMedia.Any, grid).posts
            assertTrue(any.any(::isAnimatedPost) && any.any { !isAnimatedPost(it) })
            listOf(ForYouMedia.Animated, ForYouMedia.Stills).forEach { media ->
                val owner = owner(media, grid)
                if (media == ForYouMedia.Stills) assertTrue(owner.posts.isNotEmpty())
                assertTrue("$media grid=$grid", owner.posts.all(media::admits))
                if (!grid && media == ForYouMedia.Stills) assertFalse(isAnimatedPost(owner.current))
            }
        }
    }

    @Test fun `a still that turns out to be a video once resolved leaves the Stills deck and feed`() {
        val owner = owner(ForYouMedia.Stills)
        val card = owner.current

        owner.top.remember(card.copy(isVideo = true))

        assertFalse(card.id in owner.posts.map(Post::id))
        assertNotEquals(card.id, owner.current.id)
    }

    @Test fun `a still skipped and then resolved as a video stays out of the deck on Undo and out of the remembered deck (ADR 0248)`() {
        val owner = owner(ForYouMedia.Stills)
        val card = owner.current
        assertTrue(card.id in remembered.map(Post::id))

        owner.top.deck.decide(TriageChoice.Skip, card.id)
        owner.top.remember(card.copy(isVideo = true))
        owner.top.deck.undo()

        assertNotEquals(card.id, owner.current.id)
        assertFalse(card.id in owner.posts.map(Post::id))
        assertFalse(card.id in remembered.map(Post::id))
    }

    @Test fun `the Related shelf and the similar posts a like asks for keep only stills`() {
        val owner = owner(ForYouMedia.Stills)
        owner.related.show(owner.current)
        val shelf = owner.viewerFeed.relatedPosts.loadedPosts
        assertTrue(shelf.isNotEmpty())
        assertTrue(shelf.none(::isAnimatedPost))

        trails.similar = List(4) { alternating(testPost(DECK_SOURCE, "s-$it")) }
        owner.top.deck.decide(TriageChoice.Like, owner.current.id)
        owner.top.deck.decide(TriageChoice.Skip, owner.current.id)
        val injected = owner.posts.filter { it.lane() == "s" }
        assertEquals(listOf("s-0", "s-2"), injected.map { it.id.sourcePostId })
    }

    @Test fun `each media choice remembers its own deck, and Any and Animated keep the keys they had`() {
        val keys = ForYouMedia.entries.map { media -> ForYouFeedRequest(AppSettings(), listOf(DECK_SOURCE), null, SortMode.NEWEST, media).deckKey() }
        assertEquals(3, keys.toSet().size)
        assertTrue(keys[0].endsWith("|false") && keys[1].endsWith("|true"))
    }

    @Test fun `Stills only wins when both choices are stored, so the media choice is one value`() {
        assertEquals(ForYouMedia.Stills, ForYouMedia.of(animatedOnly = true, stillsOnly = true))
        assertEquals(ForYouMedia.Animated, ForYouMedia.of(animatedOnly = true, stillsOnly = false))
        assertEquals(ForYouMedia.Any, ForYouMedia.of(animatedOnly = false, stillsOnly = false))
    }

    @Test fun `switching to Stills only builds a new Mix`() {
        val owner = owner(ForYouMedia.Any)
        owner.synchronize(deckEnvironment(media = ForYouMedia.Stills))
        assertEquals(2, lanes.builds)
        assertEquals(ForYouMedia.Stills, lanes.planned.last().media)
    }

    private fun alternating(post: Post): Post = post.copy(isVideo = post.id.sourcePostId.last().digitToInt() % 2 == 1)
}
