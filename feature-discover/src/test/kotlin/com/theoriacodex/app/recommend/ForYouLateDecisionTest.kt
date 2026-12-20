package com.theoriacodex.app.recommend

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouLateDecisionTest {
    private val engine = FakeForYouEngine(listOf("a", "b", "c"))
    private val trails = FakeTrails()
    private val actions = FakeDeckActions()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun owner() = ForYouDeckViewModel(engine, deckWiring(writeScope, trails, actions)).also { it.synchronize(deckEnvironment()) }

    private val ForYouDeckViewModel.top get() = levels.value.last()
    private val ForYouDeckViewModel.posts get() = top.feed.value.posts
    private val ForYouDeckViewModel.current get() = checkNotNull(top.deck.state.value.current)

    private fun ForYouDeckViewModel.decide(choice: TriageChoice): Post = current.also { top.deck.decide(choice, it.id) }

    @Test fun `a like that fails after a profile switch leaves the new profile's decision alone`() = runTest {
        failedLikeAcrossProfiles(listOf("second"))
    }

    @Test fun `a like that fails after switching away and back leaves the new session's decision alone`() = runTest {
        failedLikeAcrossProfiles(listOf("second", AppSettings().activeProfileId))
    }

    @Test fun `a like that fails after Start over leaves the fresh deck's decision alone`() = runTest {
        failedLikeAcrossProfiles(emptyList(), startOver = true)
    }

    private suspend fun failedLikeAcrossProfiles(switches: List<String>, startOver: Boolean = false) {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = owner()
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current))
        val gate = CompletableDeferred<Unit>().also { actions.likeGate = it }
        actions.failLike = true
        val liked = owner.decide(TriageChoice.Like)

        switches.forEach { owner.synchronize(deckEnvironment(AppSettings().copy(activeProfileId = it))) }
        if (startOver) owner.startOver()
        assertEquals(liked.id, owner.current.id)
        owner.decide(TriageChoice.Skip)
        gate.complete(Unit)

        trails.tag = listOf(liked, testPost(DECK_SOURCE, "t-2"))
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current), carry = null)
        assertEquals("t-2", owner.posts.first().id.sourcePostId)
    }
}
