package com.theoriacodex.app.recommend

import com.theoriacodex.app.creator.creatorBrowsingOf
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouAskForMoreTest {
    private val engine = FakeForYouEngine(listOf("a", "b", "c"))
    private val trails = FakeTrails()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun owner(environment: ForYouEnvironment, copiesOf: (Post) -> Set<PostId> = { setOf(it.id) }) =
        ForYouDeckViewModel(engine, deckWiring(writeScope, trails, copiesOf = copiesOf)).also { it.synchronize(environment) }

    private val ForYouDeckViewModel.top get() = levels.value.last()
    private val ForYouDeckViewModel.posts get() = top.feed.value.posts
    private val ForYouDeckViewModel.current get() = checkNotNull(top.deck.state.value.current)

    private fun ForYouDeckViewModel.decide(choice: TriageChoice): Post = current.also { top.deck.decide(choice, it.id) }

    private fun ForYouDeckViewModel.skip(count: Int) = repeat(count) { decide(TriageChoice.Skip) }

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
}
