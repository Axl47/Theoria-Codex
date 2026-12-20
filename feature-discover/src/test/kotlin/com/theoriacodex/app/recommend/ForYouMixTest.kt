package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunState
import com.theoriacodex.domain.orchestration.SourceRunStatus
import com.theoriacodex.domain.orchestration.UnifiedSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForYouMixTest {
    @Test fun `three pages in a row with nothing clean end a lane's paging, and a clean page resets the count`() {
        val lane = MixLane(lane("a"))
        lane.take(emptyList())
        lane.take(listOf(post("a-1")), needLook = { true })
        lane.take(listOf(post("a-2")))
        lane.take(emptyList())
        lane.take(emptyList())
        assertNotNull(lane.cursor)
        assertTrue(lane.canPage)

        lane.take(emptyList())
        assertNull(lane.cursor)
        assertFalse(lane.canPage)
    }

    @Test fun `a failed page leaves the lane's buffer and cursor alone, and clearing the failure lets it page again`() {
        val lane = MixLane(lane("a"))
        lane.take(listOf(post("a-1")))
        val next = checkNotNull(lane.cursor)

        repeat(3) {
            lane.take(listOf(post("a-2")), state = SourceRunState.FAILED)
            assertTrue(lane.failed)
            assertFalse(lane.canPage)
            assertEquals(listOf(post("a-1")), lane.buffer)
            assertTrue(lane.unvetted.isEmpty())
            lane.clearFailure()
        }

        assertFalse(lane.failed)
        assertTrue(lane.canPage)
        assertEquals(next, lane.cursor)
    }

    @Test fun `the Mix shows a failed page only while a lane failed and nothing else can deal or arrive`() {
        val rows = mapOf(
            "opening" to mix(),
            "nothing failed" to mix { _, b -> b.take(emptyList()) },
            "a lane failed" to mix { a, _ -> a.fail("down") },
            "a lane failed while another loads" to mix { a, b ->
                a.fail("down")
                b.loading = true
            },
            "a lane failed beside a buffered lane" to mix { a, b ->
                a.fail("down")
                b.take(listOf(post("b-1")))
            },
            "a lane failed beside a lane still vetting" to mix { a, b ->
                a.fail("down")
                b.take(listOf(post("b-1")), needLook = { true })
            },
            "a lane failed after a full deal" to mix { a, b ->
                a.fail("down")
                b.take(listOf(post("b-1")))
                deal(1) { false }
            },
        )

        assertEquals(listOf("a lane failed"), rows.filterValues { it.snapshot().pageFailed }.keys.toList())
    }

    @Test fun `a deal never releases a seen post, one already dealt, or a copy of either`() {
        val lead = post("lead")
        val seen = post("seen")
        val seenCopy = post("seen-copy")
        val first = post("first")
        val firstCopy = post("first-copy")
        val copies = mapOf(seenCopy.id to seen.id, firstCopy.id to first.id)
        val mix = ForYouMix(listOf(lane("a"), lane("b")), copiesOf = { setOfNotNull(it.id, copies[it.id]) }, leading = listOf(lead))
        val (a, b) = mix.lanes
        a.take(listOf(seen, lead, first, post("a-1")))
        b.take(listOf(seenCopy, first, firstCopy, post("b-1")))

        mix.deal(10) { it == seen.id }
        val released = mix.released.map(Post::id)
        assertEquals(released.distinct(), released)
        assertEquals(lead.id, released.first())
        assertEquals(1, released.count { it == first.id || it == firstCopy.id })
        assertTrue(released.containsAll(listOf(post("a-1").id, post("b-1").id)))
        assertEquals(4, released.size)

        b.take(listOf(post("a-1"), first, post("b-2")))
        mix.deal(10) { it == seen.id }
        assertEquals(released + post("b-2").id, mix.released.map(Post::id))
    }

    @Test fun `hiding a lane drops it from the deal and from steering, and showing it again brings it back`() {
        val mix = ForYouMix(listOf(lane("a"), lane("b")))
        val (a, b) = mix.lanes
        a.take(listOf(post("a-1"), post("a-2")))
        b.take(listOf(post("b-1"), post("b-2")))
        val ids = mix.lanes.map { it.origin.laneId }
        mix.steering = DeckSteering(ids.associateWith { 0.5 }, ids.associateWith { 1 }, credit = ids.associateWith { 0.25 })

        mix.hideLanes { "b" in it.tags }
        assertEquals(listOf(a), mix.lanes)
        val kept = setOf(a.origin.laneId)
        assertEquals(kept, mix.steering.weights.keys)
        assertEquals(kept, mix.steering.skipRuns.keys)
        assertEquals(kept, mix.steering.credit.keys)

        mix.deal(4) { false }
        assertEquals(listOf("a-1", "a-2"), mix.released.map { it.id.sourcePostId })

        mix.hideLanes { false }
        assertEquals(listOf(a, b), mix.lanes)
    }

    @Test fun `a deal asked for while no lane is open is owed whole to the cards that arrive next (ADR 0347)`() {
        val mix = ForYouMix(listOf(lane("a")))
        val a = mix.lanes.single()
        a.take(List(8) { post("a-$it") })
        mix.deal(4) { false }
        assertFalse(mix.wanted)

        mix.hideLanes { true }
        mix.addLanes(listOf(lane("b"))) { it.tags == listOf("a") }
        mix.deal(12) { false }
        assertTrue(mix.wanted)
        assertEquals(12, mix.owed(12))

        mix.lanes.single().take(List(16) { post("b-$it") })
        mix.deal(mix.owed(12)) { false }
        assertEquals(16, mix.released.size)
        assertFalse(mix.wanted)
    }

    @Test fun `lanes sharing a label are told apart by source, then by tags within a source`() {
        val mix = ForYouMix(
            listOf(
                lane("sea"),
                lane("sea", source = OTHER),
                lane("sky", codex = "Skies"),
                lane("cloud_9", codex = "Skies"),
                lane("star", source = OTHER, codex = "Skies"),
                lane("moon"),
            ),
        )
        val here = DECK_SOURCE.displayName()
        val there = OTHER.displayName()

        assertEquals(
            listOf("sea · $here", "sea · $there", "Skies · $here · sky", "Skies · $here · cloud 9", "Skies · $there", "moon"),
            mix.lanes.map { it.origin.label },
        )
    }

    private fun mix(setup: ForYouMix.(MixLane, MixLane) -> Unit = { _, _ -> }) =
        ForYouMix(listOf(lane("a"), lane("b"))).apply { setup(lanes[0], lanes[1]) }

    private fun MixLane.take(
        fresh: List<Post>,
        state: SourceRunState = SourceRunState.SUCCESS,
        needLook: (Post) -> Boolean = { false },
    ) {
        val source = lane.source
        val page = UnifiedSearchResult(emptyList(), mapOf(source to "next"), listOf(SourceRunStatus(source, state)))
        accept(checkNotNull(cursor), page, fresh, needLook)
    }

    private fun lane(tag: String, source: SourceKey = DECK_SOURCE, codex: String? = null): ForYouLane {
        val query = forYouSourceQuery(source, listOf(tag), SortMode.NEWEST)
        val cursor = FeedCursor(query, mapOf(source to query), pageTokens = mapOf(source to null))
        return ForYouLane(source, listOf(tag), cursor, codexId = codex?.let { "codex" }, codexName = codex)
    }

    private fun post(id: String): Post = testPost(DECK_SOURCE, id)

    private companion object {
        val OTHER = SourceKey.DANBOORU
    }
}
