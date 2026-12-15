package com.theoriacodex.app.recommend

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.trails.TrailPage
import com.theoriacodex.app.trails.TrailPager
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.domain.adapter.SourceFailureReason
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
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
class ForYouReconnectTest {
    private val engine = FakeForYouEngine(listOf("a", "b", "c"))
    private val trails = FakeTrails()
    private val reconnections = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun owner() = ForYouDeckViewModel(engine, deckWiring(writeScope, trails, reconnections = reconnections))
        .also { it.synchronize(deckEnvironment()) }

    private val ForYouDeckViewModel.top get() = levels.value.last()

    private fun reconnect() = check(reconnections.tryEmit(Unit))

    @Test fun `a failed Mix with nothing dealt rebuilds once per reconnect`() {
        engine.failLanes = true
        val owner = owner()
        assertEquals(ForYouMixState.Failed, owner.state.value.mix)
        val builds = engine.builds

        reconnect()
        assertEquals(builds + 1, engine.builds)
        assertEquals(ForYouMixState.Failed, owner.state.value.mix)

        engine.failLanes = false
        reconnect()
        assertEquals(builds + 2, engine.builds)
        assertEquals(ForYouMixState.Dealing, owner.state.value.mix)

        reconnect()
        assertEquals(builds + 2, engine.builds)
    }

    @Test fun `a reconnect reloads a lane that lost the network and leaves a rate-limited lane alone`() {
        engine.failing += listOf("b", "c")
        engine.failureReasons += mapOf("b" to SourceFailureReason.NETWORK, "c" to SourceFailureReason.RATE_LIMITED)
        val owner = owner()
        engine.failing.clear()
        val asked = engine.requests.size

        reconnect()

        assertEquals(listOf("b:0"), engine.requests.drop(asked).filterNot { it.startsWith("a:") })
        assertEquals(listOf(SourceFailureReason.RATE_LIMITED), owner.state.value.failures.map { it.failureReason })
    }

    @Test fun `a focused trail's failed page retries once per reconnect`() {
        val owner = owner()
        var asks = 0
        var down = true
        trails.tag = emptyList()
        trails.pager = TrailPager {
            asks++
            if (down) throw IOException("offline")
            TrailPage(listOf(testPost(DECK_SOURCE, "t-1")), canLoadMore = false)
        }
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = checkNotNull(owner.top.deck.state.value.current)))
        assertEquals(1, asks)
        assertTrue(owner.top.feed.value.pageFailed)

        reconnect()
        assertEquals(2, asks)
        assertTrue(owner.top.feed.value.pageFailed)

        down = false
        reconnect()
        assertEquals(3, asks)
        assertFalse(owner.top.feed.value.pageFailed)

        reconnect()
        assertEquals(3, asks)
    }

    @Test fun `a reconnect on the Mix alone does not retry its failed page`() {
        engine.failing += listOf("a", "b", "c")
        engine.failureReasons += listOf("a", "b", "c").associateWith { SourceFailureReason.RATE_LIMITED }
        val owner = owner()
        assertEquals(1, owner.levels.value.size)
        assertTrue(owner.top.feed.value.pageFailed)
        val asked = engine.requests.size

        reconnect()

        assertEquals(asked, engine.requests.size)
        assertTrue(owner.top.feed.value.pageFailed)
    }
}
