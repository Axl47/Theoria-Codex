package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.ChosenCodex
import com.theoriacodex.app.creator.creatorBrowsingOf
import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.trails.TrailPage
import com.theoriacodex.app.trails.TrailPager
import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouVerdict
import com.theoriacodex.data.repository.ForYouVerdictKind
import com.theoriacodex.data.repository.InMemoryForYouVerdictRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunState
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouDeckViewModelTest {
    private val engine = FakeForYouEngine(listOf("a", "b", "c"))
    private val trails = FakeTrails()
    private val actions = FakeDeckActions()
    private val quickSave = FakeDeckQuickSave()
    private val verdicts = InMemoryForYouVerdictRepository()
    private val clock = AtomicLong()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun owner(environment: ForYouEnvironment = deckEnvironment(), copiesOf: (Post) -> Set<PostId> = { setOf(it.id) }) =
        ForYouDeckViewModel(engine, deckWiring(writeScope, trails, actions, quickSave, verdicts, copiesOf, clock = clock::incrementAndGet))
            .also { it.synchronize(environment) }

    private val ForYouDeckViewModel.top get() = levels.value.last()
    private val ForYouDeckViewModel.posts get() = top.feed.value.posts
    private val ForYouDeckViewModel.current get() = checkNotNull(top.deck.state.value.current)

    private fun ForYouDeckViewModel.decide(choice: TriageChoice): Post = current.also { top.deck.decide(choice, it.id) }

    private fun ForYouDeckViewModel.skip(count: Int) = repeat(count) { decide(TriageChoice.Skip) }

    @Test fun `the Mix deals its lanes in turn and knows which lane gave each card`() {
        val owner = owner()
        assertEquals(listOf("a-0-0", "b-0-0", "c-0-0", "a-0-1"), owner.posts.map { it.id.sourcePostId })
        assertEquals(DeckOrigin.Lane(laneId("b"), "b"), owner.originOf(owner.posts[1].id))
        assertEquals(listOf("b"), owner.laneTags(owner.posts[1].id))
        assertEquals(listOf("a", "b", "c"), owner.state.value.lanes.map(ForYouLaneChoice::label))
        assertEquals(owner.top.id, owner.viewerFeed.queryHash)
    }

    @Test fun `a small batch is released as the deck nears its end and lanes running low ask for a page`() {
        val owner = owner()
        assertEquals(listOf("a:0", "b:0", "c:0"), engine.requests)
        owner.skip(1)
        assertEquals(4, owner.posts.size)
        owner.skip(1)
        assertEquals(listOf("a", "b", "c", "a", "b", "c", "a", "b"), owner.posts.lanes())
        assertEquals(listOf("a:0", "b:0", "c:0", "a:1", "b:1"), engine.requests)
    }

    @Test fun `the grid takes a screenful per deal`() {
        assertEquals(12, owner(deckEnvironment(grid = true)).posts.size)
    }

    @Test fun `a lane focus asks for the lane's own tags, is named after the lane, and carries only a card from that lane (ADR 0134)`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = owner()
        val card = owner.current
        owner.focusLane(laneId("b"))

        val asked = trails.asked.single() as TrailRequest.Tag
        assertEquals("b" to DECK_SOURCE, asked.tag to asked.source)
        assertEquals(listOf("Mix", "b"), owner.levels.value.map(ForYouLevel::label))
        assertEquals(listOf(PostId(DECK_SOURCE, "t-1")), owner.posts.map(Post::id))

        owner.popTo(0)
        owner.focusLane(laneId("a"))
        assertEquals(listOf(card.id, PostId(DECK_SOURCE, "t-1")), owner.posts.map(Post::id))
    }

    @Test fun `Undo on the Mix after an undone decision while focused restores its steering (ADR 0134)`() {
        val owner = owner()
        owner.skip(4)
        val mix = owner.top
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current))
        owner.decide(TriageChoice.Skip)
        owner.top.deck.undo()
        owner.popTo(0)

        mix.deck.undo()
        assertEquals("a-0-1", owner.current.id.sourcePostId)
        owner.decide(TriageChoice.Skip)
        assertEquals(listOf(false, false, false), owner.state.value.lanes.map(ForYouLaneChoice::cooled))
    }

    @Test fun `in the grid a focus carries no card`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = owner(deckEnvironment(grid = true))
        owner.focusLane(laneId("b"))
        assertEquals(listOf(PostId(DECK_SOURCE, "t-1")), owner.posts.map(Post::id))
    }

    @Test fun `a like asks for two unseen similar posts, which land a few cards later with their reason`() {
        val fresh = listOf(testPost(DECK_SOURCE, "s-1"), testPost(DECK_SOURCE, "s-2"), testPost(DECK_SOURCE, "s-3"))
        val owner = owner()
        val liked = owner.current
        trails.similar = listOf(liked, owner.posts[2]) + fresh
        owner.decide(TriageChoice.Like)
        assertEquals(4, owner.posts.size)
        owner.skip(1)

        assertEquals(listOf("a", "b", "c", "a", "s", "s"), owner.posts.lanes().take(6))
        assertEquals(fresh.take(2), owner.posts.subList(4, 6))
        assertEquals(DeckOrigin.Similar(liked.id), owner.originOf(fresh[0].id))
        assertEquals(listOf(liked.id), actions.liked)
    }

    @Test fun `a save asks for similar posts as a like does`() {
        val fresh = testPost(DECK_SOURCE, "s-1")
        trails.similar = listOf(fresh)
        val owner = owner()
        val saved = owner.decide(TriageChoice.Save(ChosenCodex.Existing("codex-1", "Skies")))
        owner.skip(1)

        assertEquals(DeckOrigin.Similar(saved.id), owner.originOf(fresh.id))
    }

    @Test fun `a short Similar list is topped up from the creator (ADR 0344)`() {
        val similar = testPost(DECK_SOURCE, "s-1")
        val theirs = listOf(testPost(DECK_SOURCE, "c-1"), testPost(DECK_SOURCE, "c-2"))
        trails.similar = listOf(similar)
        trails.creator = theirs
        val owner = owner(deckEnvironment(creatorBrowsing = creatorBrowsingOf(DECK_SOURCE)))
        val liked = owner.current
        owner.decide(TriageChoice.Like)
        owner.skip(1)

        assertEquals(listOf(similar, theirs[0]), owner.posts.subList(4, 6))
        assertEquals(DeckOrigin.Similar(liked.id), owner.originOf(similar.id))
        assertEquals(DeckOrigin.Creator(liked.id, checkNotNull(liked.creatorProfile)), owner.originOf(theirs[0].id))
        assertTrue(theirs[1] !in owner.posts)
    }

    @Test fun `the creator top-up skips a copy of the Similar card (ADR 0344)`() {
        val similar = testPost(DECK_SOURCE, "s-1")
        val copy = testPost(DECK_SOURCE, "c-copy")
        val other = testPost(DECK_SOURCE, "c-2")
        trails.similar = listOf(similar)
        trails.creator = listOf(copy, other)
        val copies = { post: Post -> if (post.id == similar.id || post.id == copy.id) setOf(similar.id, copy.id) else setOf(post.id) }
        val owner = owner(deckEnvironment(creatorBrowsing = creatorBrowsingOf(DECK_SOURCE)), copiesOf = copies)
        owner.decide(TriageChoice.Like)
        owner.skip(1)

        assertEquals(listOf(similar, other), owner.posts.subList(4, 6))
    }

    @Test fun `a save on a source without similar posts asks its creator instead`() {
        trails.creator = listOf(testPost(DECK_SOURCE, "s-1"))
        val owner = owner(deckEnvironment(creatorBrowsing = creatorBrowsingOf(DECK_SOURCE)))
        val saved = owner.decide(TriageChoice.Save(ChosenCodex.Existing("codex-1", "Skies")))
        owner.skip(1)

        assertEquals(DeckOrigin.Creator(saved.id, checkNotNull(saved.creatorProfile)), owner.originOf(owner.posts[4].id))
        assertEquals(listOf(saved.id), quickSave.saved)
        assertTrue(quickSave.fromForYou)
    }

    @Test fun `a run of skips lowers its lane and writes nothing`() {
        engine.tags = listOf("a", "b")
        val owner = owner()
        repeat(3) {
            owner.decide(TriageChoice.Skip)
            owner.decide(TriageChoice.Like)
        }
        assertEquals(listOf("b", "a", "b", "b"), owner.posts.lanes().subList(8, 12))
        assertEquals(3, actions.liked.size)
        assertTrue(actions.hidden.isEmpty() && quickSave.saved.isEmpty() && trails.asked.none { it.from.id.sourcePostId.startsWith("a") })
    }

    @Test fun `undoing the skip that lowered a lane gives the lane its share back`() {
        engine.tags = listOf("a", "b")
        val owner = owner()
        repeat(2) {
            owner.decide(TriageChoice.Skip)
            owner.decide(TriageChoice.Like)
        }
        val third = owner.decide(TriageChoice.Skip)
        owner.top.deck.undo()
        assertSame(third, owner.current)
        owner.decide(TriageChoice.Like)
        owner.decide(TriageChoice.Like)
        assertEquals(listOf("a", "b", "a", "b"), owner.posts.lanes().subList(8, 12))
    }

    @Test fun `every swipe is logged under the profile with its preview, and undo removes it`() = runTest {
        val owner = owner()
        val liked = owner.decide(TriageChoice.Like)
        val skipped = owner.decide(TriageChoice.Skip)
        val undone = owner.decide(TriageChoice.Skip)
        owner.top.deck.undo()

        val profile = AppSettings().activeProfileId
        assertEquals(
            listOf(skipped.id to ForYouVerdictKind.SKIPPED, liked.id to ForYouVerdictKind.LIKED),
            verdicts.verdicts(profile).map { it.postId to it.kind },
        )
        assertEquals(liked.preview.url, verdicts.verdicts(profile).last().previewUrl)
        assertFalse(verdicts.verdicts(profile).any { it.postId == undone.id })
    }

    @Test fun `a copy of a kept post on another site is not dealt, nor a second copy of a dealt one`() {
        val kept = testPost(SourceKey.PIXIV, "kept")
        val copies = mapOf("b-0-0" to setOf(kept.id), "c-0-0" to setOf(testPost(DECK_SOURCE, "a-0-0").id))
        val owner = owner(deckEnvironment(kept = setOf(kept.id))) { post -> copies[post.id.sourcePostId].orEmpty() + post.id }

        assertEquals(listOf("a-0-0", "b-0-1", "c-0-1", "a-0-1"), owner.posts.map { it.id.sourcePostId })
    }

    @Test fun `undoing a like takes back the posts it asked for`() {
        trails.similar = listOf(testPost(DECK_SOURCE, "s-1"), testPost(DECK_SOURCE, "s-2"))
        val owner = owner()
        val liked = owner.decide(TriageChoice.Like)
        owner.top.deck.undo()
        assertEquals(listOf(liked.id), actions.unliked)
        owner.skip(6)
        assertFalse("s" in owner.posts.lanes())
    }

    @Test fun `a like that fails to save brings its card back and takes back the posts it asked for`() {
        trails.similar = listOf(testPost(DECK_SOURCE, "s-1"), testPost(DECK_SOURCE, "s-2"))
        actions.failLike = true
        val owner = owner()
        val liked = owner.decide(TriageChoice.Like)
        assertSame(liked, owner.current)
        owner.skip(6)
        assertFalse("s" in owner.posts.lanes())
    }

    @Test fun `hiding a tag mid-session drops its lane, its Filters entry and its cards`() {
        val owner = owner()
        owner.synchronize(deckEnvironment(hiding("b")))
        assertEquals(listOf("a", "c"), owner.state.value.lanes.map(ForYouLaneChoice::label))
        assertEquals(listOf("a", "c", "a"), owner.posts.lanes())
        owner.skip(5)
        assertFalse("b" in owner.posts.lanes())
        assertEquals(1, engine.builds)

        owner.synchronize(deckEnvironment())
        assertEquals(listOf("a", "b", "c"), owner.state.value.lanes.map(ForYouLaneChoice::label))
        owner.skip(4)
        assertTrue("b" in owner.posts.lanes().takeLast(4))
    }

    @Test fun `a post whose resolved copy carries a hidden tag leaves the level's feed and its deck`() {
        val owner = owner(deckEnvironment(hiding("x")))
        val post = owner.current
        owner.top.remember(post.copy(canonicalTags = post.canonicalTags + "x"))
        assertFalse(post.id in owner.posts.map(Post::id))
        assertNotEquals(post.id, owner.current.id)
    }

    @Test fun `selected sources that can no longer run leave the rest, then read as every source`() {
        engine.sources = listOf(DECK_SOURCE, SourceKey.PIXIV)
        val chosen = deckEnvironment().copy(selectedSources = setOf(DECK_SOURCE, SourceKey.IWARA))
        val owner = owner(chosen)
        assertEquals(setOf(DECK_SOURCE), owner.state.value.selectedSources)

        engine.sources = listOf(SourceKey.PIXIV)
        owner.synchronize(chosen)

        assertEquals(emptySet<SourceKey>(), owner.state.value.selectedSources)
        assertEquals(emptySet<SourceKey>(), engine.planned.last().selectedSources)
    }

    @Test fun `changing the selected sources deals a new Mix without the other selection's cards`() {
        engine.sources = listOf(DECK_SOURCE, SourceKey.PIXIV)
        val owner = owner()
        val mix = owner.top.id
        assertTrue(owner.posts.isNotEmpty())
        val gate = CompletableDeferred<Unit>().also { engine.planGate = it }

        owner.synchronize(deckEnvironment().copy(selectedSources = setOf(SourceKey.PIXIV)))

        assertNotEquals(mix, owner.top.id)
        assertEquals(emptyList<Post>(), owner.posts)
        gate.complete(Unit)
        assertEquals(setOf(SourceKey.PIXIV), engine.planned.last().selectedSources)
    }

    @Test fun `a lane cooled by skips reads as cooled until its lanes are warmed (ADR 0070)`() {
        val owner = owner()
        repeat(9) { if (owner.originOf(owner.current.id) == DeckOrigin.Lane(laneId("b"), "b")) owner.decide(TriageChoice.Skip) else owner.decide(TriageChoice.Like) }
        assertEquals(listOf(false, true, false), owner.state.value.lanes.map(ForYouLaneChoice::cooled))

        owner.warmLanes()
        assertEquals(listOf(false, false, false), owner.state.value.lanes.map(ForYouLaneChoice::cooled))
    }

    @Test fun `removing a hide the Mix was built under brings its lane in and keeps the deck`() {
        val owner = owner(deckEnvironment(hiding("b")))
        assertEquals(listOf("a", "c"), owner.state.value.lanes.map(ForYouLaneChoice::label))
        owner.skip(1)
        val level = owner.top
        val card = owner.current

        owner.synchronize(deckEnvironment())
        assertSame(level, owner.top)
        assertSame(card, owner.current)
        assertEquals(listOf("a", "c", "b"), owner.state.value.lanes.map(ForYouLaneChoice::label))
        owner.skip(4)
        assertTrue("b" in owner.posts.lanes())
    }

    @Test fun `removing the hide that left the Mix without lanes builds it`() {
        engine.tags = listOf("b")
        val owner = owner(deckEnvironment(hiding("b")))
        assertEquals(ForYouMixState.NoLanes, owner.state.value.mix)

        owner.synchronize(deckEnvironment())
        assertEquals(ForYouMixState.Dealing, owner.state.value.mix)
        assertEquals(listOf("b", "b", "b", "b"), owner.posts.lanes())
    }

    @Test fun `a tag hidden again while its lane is planned stays out until its hide goes`() {
        val owner = owner(deckEnvironment(hiding("b")))
        val gate = CompletableDeferred<Unit>().also { engine.planGate = it }
        owner.synchronize(deckEnvironment())
        owner.synchronize(deckEnvironment(hiding("b")))
        engine.planGate = null
        gate.complete(Unit)
        assertEquals(listOf("a", "c"), owner.state.value.lanes.map(ForYouLaneChoice::label))

        owner.synchronize(deckEnvironment())
        assertEquals(listOf("a", "c", "b"), owner.state.value.lanes.map(ForYouLaneChoice::label))
    }

    @Test fun `hiding the last lane ends the grid instead of leaving it loading`() {
        engine.tags = listOf("a")
        val owner = owner(deckEnvironment(grid = true))
        assertTrue(owner.posts.isNotEmpty())

        owner.synchronize(deckEnvironment(hiding("a"), grid = true))
        val feed = owner.top.feed.value
        assertTrue(feed.posts.isEmpty())
        assertFalse(feed.loadingMore || feed.canLoadMore)
    }

    @Test fun `the first lane to answer deals, and lanes that answer later join the rotation`() {
        engine.hold("a", "b", "c")
        val owner = owner()
        assertTrue(owner.posts.isEmpty() && owner.top.feed.value.loadingMore)

        engine.release("b")
        assertEquals(listOf("b", "b", "b", "b"), owner.posts.lanes())
        engine.release("a")
        engine.release("c")
        owner.skip(2)
        assertEquals(listOf("a", "b", "c", "a"), owner.posts.lanes().drop(4))
    }

    @Test fun `lanes with the same tag on two sources say which source each is, also when added together`() {
        val cursor = FeedCursor(Query.newest(DECK_SOURCE))
        val mix = ForYouMix(listOf(ForYouLane(DECK_SOURCE, listOf("fog"), cursor), ForYouLane(SourceKey.PIXIV, listOf("fog"), cursor), ForYouLane(SourceKey.PIXIV, listOf("sea"), cursor)))
        assertEquals(
            listOf("fog · ${DECK_SOURCE.displayName()}", "fog · ${SourceKey.PIXIV.displayName()}", "sea"),
            mix.lanes.map { it.origin.label },
        )

        val added = ForYouMix(listOf(ForYouLane(DECK_SOURCE, listOf("sea"), cursor)))
        added.addLanes(listOf(ForYouLane(DECK_SOURCE, listOf("fog"), cursor), ForYouLane(SourceKey.PIXIV, listOf("fog"), cursor)))
        assertEquals(
            listOf("sea", "fog · ${DECK_SOURCE.displayName()}", "fog · ${SourceKey.PIXIV.displayName()}"),
            added.lanes.map { it.origin.label },
        )
    }

    @Test fun `a fork focuses in place, leading with the card and leaving out its copies (ADR 0134)`() {
        val copy = testPost(DECK_SOURCE, "t-copy")
        val owner = owner(copiesOf = { post -> if (post.id == copy.id) setOf(copy.id, PostId(DECK_SOURCE, "b-0-0")) else setOf(post.id) })
        owner.skip(1)
        val mix = owner.top
        val card = owner.current
        trails.tag = listOf(card, copy, testPost(DECK_SOURCE, "t-1"))
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = card))

        assertEquals(listOf("Mix", "sea"), owner.levels.value.map(ForYouLevel::label))
        assertSame(card, owner.current)
        assertEquals(listOf(card.id, PostId(DECK_SOURCE, "t-1")), owner.posts.map(Post::id))
        assertEquals(owner.top.id, owner.viewerFeed.queryHash)
        assertEquals(listOf("sea"), owner.top.query?.includeTags)

        owner.popTo(0)
        assertSame(mix, owner.levels.value.single())
        assertSame(card, owner.current)
        assertEquals(mix.id, owner.viewerFeed.queryHash)
        mix.deck.undo()
        assertEquals("a-0-0", owner.current.id.sourcePostId)
    }

    @Test fun `a trail's page that lands after a deeper focus closes passes over what was decided there (ADR 0134)`() {
        val gate = CompletableDeferred<Unit>()
        val late = testPost(DECK_SOURCE, "t-late")
        val first = listOf(testPost(DECK_SOURCE, "t-1"), testPost(DECK_SOURCE, "t-2"))
        var pages = 0
        trails.tag = emptyList()
        trails.pager = TrailPager {
            if (pages++ == 0) TrailPage(first, canLoadMore = true) else gate.await().let { TrailPage(first + late, canLoadMore = false) }
        }
        val owner = owner()
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current))
        owner.skip(1)
        trails.pager = null
        trails.similar = listOf(late)
        owner.fork(TrailRequest.Similar(owner.current))
        owner.skip(2)

        owner.popTo(1)
        gate.complete(Unit)
        assertEquals("t-2", owner.current.id.sourcePostId)
        owner.skip(1)
        assertTrue(owner.top.deck.state.value.finished)
    }

    @Test fun `Undo after Reset keeps the lanes warm (ADR 0134)`() {
        val owner = owner()
        val b = DeckOrigin.Lane(laneId("b"), "b")
        repeat(9) { owner.decide(if (owner.originOf(owner.current.id) == b) TriageChoice.Skip else TriageChoice.Like) }
        while (owner.originOf(owner.current.id) != b) owner.decide(TriageChoice.Like)
        owner.decide(TriageChoice.Like)
        owner.warmLanes()

        owner.top.deck.undo()
        assertEquals(listOf(false, false, false), owner.state.value.lanes.map(ForYouLaneChoice::cooled))
    }

    @Test fun `a like on a focus that fails after the focus closed says so (ADR 0134)`() = runTest {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = owner()
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current))
        val gate = CompletableDeferred<Unit>().also { actions.likeGate = it }
        actions.failLike = true
        owner.decide(TriageChoice.Like)
        owner.popTo(0)
        gate.complete(Unit)

        assertEquals("Couldn't like", owner.messages.first())
    }

    @Test fun `the Mix passes over cards decided while focused, and Undo cannot reach back over them (ADR 0134)`() {
        val owner = owner()
        owner.skip(1)
        val mix = owner.top
        val card = owner.current
        val ahead = owner.posts[2]
        trails.tag = listOf(ahead, testPost(DECK_SOURCE, "t-1"))
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = card))
        owner.skip(2)

        owner.popTo(0)
        assertEquals("a-0-1", owner.current.id.sourcePostId)
        assertNull(mix.deck.state.value.last)
        mix.deck.undo()
        assertEquals("a-0-1", owner.current.id.sourcePostId)
        owner.skip(8)
        assertEquals(2, owner.posts.count { it.id == card.id || it.id == ahead.id })
    }

    @Test fun `a like while focused asks the Mix for more and steers the carried card's lane (ADR 0134)`() {
        val fresh = listOf(testPost(DECK_SOURCE, "s-1"), testPost(DECK_SOURCE, "s-2"))
        val owner = owner()
        val card = owner.current
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        trails.similar = fresh
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = card))
        owner.decide(TriageChoice.Like)

        assertEquals(listOf(card.id), actions.liked)
        assertTrue(trails.asked.none { it is TrailRequest.Similar })
        owner.popTo(0)
        assertEquals(TrailRequest.Similar(card), trails.asked.last())
        owner.skip(4)
        assertEquals(DeckOrigin.Similar(card.id), owner.originOf(fresh[0].id))
        assertTrue(fresh[0] in owner.posts)
    }

    @Test fun `likes, undos and focus changes in any order ask for the last three focused likes on return`() {
        repeat(40) { seed ->
            val random = Random(seed)
            val asks = FakeTrails()
            val owner = ForYouDeckViewModel(
                FakeForYouEngine(listOf("a", "b", "c"), pages = 40),
                deckWiring(writeScope, asks, actions, quickSave, InMemoryForYouVerdictRepository(), clock = clock::incrementAndGet),
            ).also { it.synchronize(deckEnvironment()) }
            val held = mutableListOf<PostId>()
            val expected = mutableListOf<PostId>()
            var focuses = 0
            repeat(60) { step ->
                val focused = owner.levels.value.size > 1
                val deck = owner.top.deck.state.value
                when (random.nextInt(6)) {
                    0, 1, 2 -> deck.current?.let {
                        owner.decide(TriageChoice.Like)
                        if (!focused) expected += it.id else {
                            held += it.id
                            if (held.size > 3) held.removeAt(0)
                        }
                    }
                    3 -> deck.last?.let { last ->
                        owner.top.deck.undo()
                        held -= last.post.id
                    }
                    4 -> deck.current?.let { from ->
                        asks.tag = List(30) { testPost(DECK_SOURCE, "t-${focuses}-$it") }
                        focuses++
                        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = from))
                    }
                    else -> if (focused) {
                        val depth = random.nextInt(owner.levels.value.size - 1)
                        owner.popTo(depth)
                        if (depth == 0) {
                            expected += held
                            held.clear()
                        }
                    }
                }
                val asked = asks.asked.filterIsInstance<TrailRequest.Similar>().map { it.from.id }
                assertEquals("seed $seed step $step", expected, asked)
            }
        }
    }

    @Test fun `a card swiped before its focus opens is left out of it (ADR 0134)`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val gate = CompletableDeferred<Unit>().also { trails.gate = it }
        val owner = owner()
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current))
        owner.skip(1)
        gate.complete(Unit)

        assertEquals(listOf(PostId(DECK_SOURCE, "t-1")), owner.posts.map(Post::id))
    }

    @Test fun `a trail leaves out what was decided or kept before it opened, and keeps the cards decided on it`() {
        val keptBefore = testPost(DECK_SOURCE, "t-kept")
        val fresh = listOf(testPost(DECK_SOURCE, "t-1"), testPost(DECK_SOURCE, "t-2"))
        val owner = owner(deckEnvironment(kept = setOf(keptBefore.id)))
        val skipped = owner.decide(TriageChoice.Skip)
        trails.tag = listOf(skipped, keptBefore) + fresh
        val carried = owner.current
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = carried))
        assertEquals(listOf(carried) + fresh, owner.posts)

        owner.skip(1)
        val liked = owner.decide(TriageChoice.Like)
        owner.synchronize(deckEnvironment(kept = setOf(keptBefore.id, liked.id)))
        assertEquals(listOf(carried) + fresh, owner.posts)
        owner.top.deck.undo()
        assertSame(liked, owner.current)
    }

    @Test fun `a second fork while one resolves does nothing`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val gate = CompletableDeferred<Unit>().also { trails.gate = it }
        val owner = owner()
        val request = TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current)
        owner.fork(request)
        owner.fork(request)
        gate.complete(Unit)

        assertEquals(1, trails.asked.size)
        assertEquals(listOf("Mix", "sea"), owner.levels.value.map(ForYouLevel::label))
    }

    @Test fun `a fork that resolves after its level was replaced is dropped`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val gate = CompletableDeferred<Unit>().also { trails.gate = it }
        val owner = owner()
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current))
        val mix = owner.top
        owner.rebuild()
        gate.complete(Unit)

        assertEquals(listOf("Mix"), owner.levels.value.map(ForYouLevel::label))
        assertNotEquals(mix.id, owner.top.id)
    }

    @Test fun `a fork that cannot open says so and stays on the Mix`() = runTest {
        val owner = owner()
        owner.fork(TrailRequest.Similar(owner.current))
        assertEquals("Couldn't open similar posts", owner.messages.first())
        assertEquals(1, owner.levels.value.size)
    }

    @Test fun `a recreated owner deals a fresh Mix without the profile's recent skips`() {
        val first = owner()
        first.skip(3)
        val second = owner()
        assertNotEquals(first.top.id, second.top.id)
        assertEquals(listOf("a-0-1", "b-0-1", "c-0-1", "a-0-2"), second.posts.map { it.id.sourcePostId })
        assertEquals(0, second.top.deck.state.value.index)
        assertEquals(2, engine.builds)
    }

    @Test fun `Start over deals a small source's skipped posts again, while Refresh keeps them out`() {
        val small = FakeForYouEngine(listOf("a"), pages = 1, pageSize = 4)
        fun smallOwner() = ForYouDeckViewModel(small, deckWiring(writeScope, trails, actions, quickSave, verdicts, clock = clock::incrementAndGet))
            .also { it.synchronize(deckEnvironment()) }
        smallOwner().skip(4)

        val next = smallOwner()
        assertTrue(next.posts.isEmpty())
        assertFalse(next.top.feed.value.canLoadMore)
        next.rebuild()
        assertTrue(next.posts.isEmpty())
        next.startOver()
        assertEquals(listOf("a-0-0", "a-0-1", "a-0-2", "a-0-3"), next.posts.map { it.id.sourcePostId })
    }

    @Test fun `a trail still offers posts skipped in an earlier session`() = runTest {
        val skipped = testPost(DECK_SOURCE, "t-1")
        verdicts.record(ForYouVerdict(AppSettings().activeProfileId, skipped.id, ForYouVerdictKind.SKIPPED, 1, null))
        trails.creator = listOf(skipped, testPost(DECK_SOURCE, "t-2"))
        val owner = owner(deckEnvironment(creatorBrowsing = creatorBrowsingOf(DECK_SOURCE)))
        val carried = owner.current
        owner.fork(TrailRequest.Creator(checkNotNull(carried.creatorProfile), carried))
        assertEquals(listOf(carried.id, skipped.id, PostId(DECK_SOURCE, "t-2")), owner.posts.map(Post::id))
    }

    @Test fun `a session's skips stay out of a refreshed Mix`() {
        val owner = owner()
        val skipped = List(2) { owner.decide(TriageChoice.Skip) }
        owner.rebuild()
        assertTrue(owner.posts.none { it in skipped })
    }

    @Test fun `posts the profile already liked or saved are not dealt`() {
        val kept = lanePost("b", 0, 0).id
        assertFalse(kept in owner(deckEnvironment(kept = setOf(kept))).posts.map(Post::id))
    }

    @Test fun `a lane that fails waits in the status row while the others deal, and Retry asks again`() {
        engine.failing += "b"
        val owner = owner()
        assertEquals(listOf(SourceRunState.FAILED), owner.state.value.failures.map { it.state })
        assertEquals(listOf("a", "c", "a", "c"), owner.posts.lanes())

        engine.failing.clear()
        owner.retrySource(DECK_SOURCE)
        assertTrue(owner.state.value.failures.isEmpty())
        owner.skip(2)
        assertTrue("b" in owner.posts.lanes())
    }

    @Test fun `a Mix with nothing to deal says why`() {
        engine.sources = emptyList()
        assertEquals(ForYouMixState.NoSources, owner().state.value.mix)

        engine.sources = listOf(DECK_SOURCE)
        engine.tags = emptyList()
        val empty = owner()
        assertEquals(ForYouMixState.NoLanes, empty.state.value.mix)
        assertFalse(empty.top.feed.value.canLoadMore)
    }

    @Test fun `lanes that cannot be built fail the Mix until Retry builds them`() {
        engine.failLanes = true
        val owner = owner()
        assertEquals(ForYouMixState.Failed, owner.state.value.mix)
        assertTrue(owner.top.feed.value.pageFailed)

        engine.failLanes = false
        owner.top.retryPage()
        assertEquals(ForYouMixState.Dealing, owner.state.value.mix)
        assertEquals(4, owner.posts.size)
    }
}
