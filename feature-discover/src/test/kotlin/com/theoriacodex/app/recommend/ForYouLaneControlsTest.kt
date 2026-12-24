package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouVerdictRepository
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal val DIAL_PROFILE = AppSettings().activeProfileId

internal fun dialKey(tag: String) = ForYouLaneDialKey.of(DECK_SOURCE, tag)

internal fun Post.lane(): String = id.sourcePostId.substringBefore('-')

internal class FlakyDials(private val inner: ForYouLaneDialsRepository) : ForYouLaneDialsRepository by inner {
    var failing = false

    override suspend fun update(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials) {
        if (failing) {
            failing = false
            throw IOException("disk full")
        }
        inner.update(profileId, transform)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouLaneControlsTest {
    private val engine = FakeForYouEngine(listOf("a", "b", "c"))
    private val trails = FakeTrails()
    private val actions = FakeDeckActions()
    private val verdicts = InMemoryForYouVerdictRepository()
    private val dials = FlakyDials(InMemoryForYouLaneDialsRepository())

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun owner(environment: ForYouEnvironment = deckEnvironment(), engine: ForYouRouteEngine = this.engine) =
        ForYouDeckViewModel(engine, deckWiring(writeScope, trails = trails, actions = actions, verdicts = verdicts, dials = dials))
            .also { it.synchronize(environment) }

    private val ForYouDeckViewModel.top get() = levels.value.last()
    private val ForYouDeckViewModel.posts get() = top.feed.value.posts
    private val ForYouDeckViewModel.deck get() = top.deck.state.value
    private val ForYouDeckViewModel.current get() = checkNotNull(deck.current)
    private val ForYouDeckViewModel.labels get() = state.value.lanes.map(ForYouLaneChoice::label)

    private fun ForYouDeckViewModel.skip(count: Int) = repeat(count) { top.deck.decide(TriageChoice.Skip, current.id) }

    private fun ForYouDeckViewModel.softened(label: String) = state.value.lanes.single { it.label == label }.softened

    @Test fun `Show less changes only the weights of future deals, so the card on screen and the dealt deck stay (ADR 0249)`() {
        val owner = owner()
        val dealt = owner.deck.posts
        val current = owner.current.id
        val feed = owner.posts

        owner.showLess(laneId("a"))

        assertTrue(owner.softened("a"))
        assertEquals(dealt, owner.deck.posts)
        assertEquals(current, owner.current.id)
        assertEquals(feed, owner.posts)
        assertEquals(listOf("a", "b", "c"), owner.labels)
        assertTrue(actions.hid.isEmpty())

        owner.skip(dealt.size)
        owner.skip(16)
        val later = owner.deck.posts.drop(dealt.size).map { it.lane() }
        assertTrue(later.count { it == "a" } < later.count { it == "b" })
        assertTrue(later.count { it == "a" } < later.count { it == "c" })
    }

    @Test fun `Show less sticks through a like, Reset, Undo and a relaunch, and Show more ends it (ADR 0249)`() {
        val owner = owner()
        owner.showLess(laneId("a"))
        assertTrue(owner.softened("a"))
        assertFalse(owner.softened("b"))

        owner.top.deck.decide(TriageChoice.Like, owner.current.id)
        owner.warmLanes()
        owner.top.deck.undo()
        assertTrue(owner.softened("a"))

        val relaunched = owner()
        assertTrue(relaunched.softened("a"))
        val menu = forYouLaneActions(relaunched.state.value.lanes.first(), relaunched)
        assertEquals(listOf("Play", "Show more of this", "Snooze for today"), menu.map { it.label })
        menu.single { it.label == "Show more of this" }.run()
        assertFalse(relaunched.softened("a"))
        assertTrue(actions.hid.isEmpty())
    }

    @Test fun `a softened lane keeps its weight through hide, another dial edit and unhide (ADR 0249)`() = runTest {
        val owner = owner()
        owner.showLess(laneId("a"))
        assertTrue(owner.softened("a"))

        owner.synchronize(deckEnvironment(hiding("a")))
        owner.showLess(laneId("b"))
        owner.synchronize(deckEnvironment())

        assertTrue(owner.softened("a"))
        assertTrue(owner.softened("b"))
    }

    @Test fun `Show more restores a lane softened through a tag it now holds as a partner`() = runTest {
        engine.tags = listOf("x+a", "c")
        dials.update(DIAL_PROFILE) { it.copy(showLess = setOf(dialKey("a"))) }
        val owner = owner()
        assertTrue(owner.softened("x + a"))
        assertFalse(owner.softened("c"))

        forYouLaneActions(owner.state.value.lanes.first(), owner).single { it.label == "Show more of this" }.run()

        assertFalse(owner.softened("x + a"))
        assertEquals(ForYouLaneDials(), dials.observe(DIAL_PROFILE).first())
    }

    @Test fun `a dial that cannot be saved says so and changes nothing`() = runTest {
        dials.failing = true
        val owner = owner()
        owner.showLess(laneId("b"))

        assertEquals("Couldn't save", owner.messages.first())
        assertFalse(owner.softened("b"))
        assertEquals(listOf("a", "b", "c"), owner.labels)
    }

    @Test fun `hiding a creator takes their cards out of every lane and keeps the lanes, the plan and Undo (ADR 0089)`() {
        val owner = owner()
        val mika = CreatorProfile(SourceKey.PIXIV, "Mika", "7", uploadsQuery = "7")
        val byMika = owner.posts.first { it.id != owner.current.id }
        owner.top.remember(byMika.copy(creatorProfiles = listOf(mika)))
        owner.skip(1)
        owner.synchronize(deckEnvironment(hidingCreator(mika)))

        assertFalse(byMika.id in owner.posts.map(Post::id))
        assertNotEquals(byMika.id, owner.current.id)
        assertEquals(listOf("a", "b", "c"), owner.state.value.lanes.map(ForYouLaneChoice::label))
        assertEquals(1, engine.builds)
        assertTrue(owner.top.deck.state.value.last != null)

        owner.synchronize(deckEnvironment())
        assertTrue(byMika.id in owner.posts.map(Post::id))
    }

    @Test fun `hiding a booru artist takes the lane of their tag until they are unhidden (ADR 0089)`() {
        val owner = owner(deckEnvironment(hidingCreator(CreatorProfile(DECK_SOURCE, "b", "b", uploadsQuery = "b"))))
        assertEquals(listOf("a", "c"), owner.state.value.lanes.map(ForYouLaneChoice::label))

        owner.synchronize(deckEnvironment())
        assertEquals(listOf("a", "c", "b"), owner.state.value.lanes.map(ForYouLaneChoice::label))
    }

    @Test fun `only a creator's trail tells its deck that every card is theirs (ADR 0089)`() {
        val owner = owner()
        assertFalse(owner.top.deck.ofCreator)
        trails.creator = listOf(lanePost("z", 0, 0))
        owner.fork(TrailRequest.Creator(CreatorProfile(DECK_SOURCE, "b", "b", uploadsQuery = "b"), owner.current))
        assertEquals(2, owner.levels.value.size)
        assertTrue(owner.top.deck.ofCreator)
    }
}
