package com.theoriacodex.app.recommend

import com.theoriacodex.domain.model.MediaFilter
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
    private val searched = mutableListOf<MediaFilter>()
    private val related = object : RelatedPostsLoading {
        override fun supports(source: SourceKey) = true
        override fun within(media: MediaFilter): RelatedPostsLoading = also { searched += media }
        override suspend fun load(seed: Post): List<Post> = List(6) { alternating(testPost(DECK_SOURCE, "r-$it")) }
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

    @Test fun `each media choice keeps only its members in the deck and the grid (ADR 0249)`() {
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

    @Test fun `a card on screen that resolves as a video stays, and the remembered deck leaves it out (ADR 0249)`() {
        val owner = owner(ForYouMedia.Stills)
        val card = owner.current
        assertTrue(card.id in remembered.map(Post::id))

        owner.top.remember(card.copy(isVideo = true))

        assertEquals(card.id, owner.current.id)
        assertTrue(card.id in owner.posts.map(Post::id))
        assertFalse(card.id in remembered.map(Post::id))
    }

    @Test fun `the Related shelf and the similar posts a like asks for keep only stills (ADR 0249)`() {
        val owner = owner(ForYouMedia.Stills)
        owner.related.show(owner.current)
        val shelf = owner.viewerFeed.relatedPosts.loadedPosts
        assertTrue(shelf.isNotEmpty())
        assertTrue(shelf.none(::isAnimatedPost))

        owner.top.deck.decide(TriageChoice.Like, owner.current.id)
        owner.top.deck.decide(TriageChoice.Skip, owner.current.id)
        val injected = owner.posts.filter { it.lane() == "r" }
        assertEquals(listOf("r-0", "r-2"), injected.map { it.id.sourcePostId })
    }

    @Test fun `Animated only makes the shelf and the similar posts a like asks for search animated posts (ADR 0344)`() {
        listOf(ForYouMedia.Animated to MediaFilter.ANIMATED, ForYouMedia.Any to MediaFilter.ANY).forEach { (media, filter) ->
            searched.clear()
            val owner = owner(media)
            owner.related.show(owner.current)
            owner.top.deck.decide(TriageChoice.Like, owner.current.id)

            assertEquals(listOf(filter, filter), searched)
        }
    }

    @Test fun `each media choice remembers its own deck, and Any and Animated keep the keys they had`() {
        val keys = ForYouMedia.entries.map { media -> ForYouFeedRequest(AppSettings(), listOf(DECK_SOURCE), emptySet(), SortMode.NEWEST, media).deckKey() }
        assertEquals(3, keys.toSet().size)
        assertTrue(keys[0].endsWith("|false") && keys[1].endsWith("|true"))
    }

    @Test fun `Stills only wins when both choices are stored, so the media choice is one value`() {
        assertEquals(ForYouMedia.Stills, ForYouMedia.of(animatedOnly = true, stillsOnly = true))
        assertEquals(ForYouMedia.Animated, ForYouMedia.of(animatedOnly = true, stillsOnly = false))
        assertEquals(ForYouMedia.Any, ForYouMedia.of(animatedOnly = false, stillsOnly = false))
    }

    @Test fun `switching to Stills only discards the plan and deals a fresh Mix of stills (ADR 0249)`() {
        val owner = owner(ForYouMedia.Any)
        assertTrue(owner.posts.any(::isAnimatedPost))

        owner.synchronize(deckEnvironment(media = ForYouMedia.Stills))

        assertEquals(2, lanes.builds)
        assertEquals(ForYouMedia.Stills, lanes.planned.last().media)
        assertTrue(owner.posts.isNotEmpty())
        assertTrue(owner.posts.none(::isAnimatedPost))
    }

    private fun alternating(post: Post): Post = post.copy(isVideo = post.id.sourcePostId.last().digitToInt() % 2 == 1)
}
