package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.domain.model.SortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForYouMixOwnershipTest {
    private fun lane(vararg tags: String, codex: String? = null): ForYouLane {
        val query = forYouSourceQuery(DECK_SOURCE, tags.toList(), SortMode.NEWEST)
        return ForYouLane(DECK_SOURCE, tags.toList(), FeedCursor(query, mapOf(DECK_SOURCE to query)), codexId = codex, codexName = codex)
    }

    private val ForYouMix.owners get() = every.map { it.lane.codexId }

    @Test fun `lanes that arrive on a wake or an unhide never run the query a Codex lane owns, whichever came first (ADR 0248)`() {
        val codexFirst = ForYouMix(listOf(lane("fox", codex = "foxes"), lane("owl")))
        assertFalse(codexFirst.addLanes(listOf(lane("Fox"), lane("fox"))))
        assertEquals(listOf("foxes", null), codexFirst.owners)

        val ordinaryFirst = ForYouMix(listOf(lane("fox"), lane("owl")))
        assertTrue(ordinaryFirst.addLanes(listOf(lane("fox", codex = "foxes"))))
        assertEquals(listOf(null, "foxes"), ordinaryFirst.owners)
        assertEquals(listOf("owl"), ordinaryFirst.every.filter { it.lane.codexId == null }.map { it.lane.tags.single() })
        assertEquals(ordinaryFirst.every, ordinaryFirst.lanes)
    }
}
