package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.vision.PictureLikeness
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexLaneTasteTest {
    private val codexLane = ForYouLane(DECK_SOURCE, listOf("fox"), FeedCursor(Query.newest(DECK_SOURCE)), codexId = "codex", codexName = "Foxes")
    private val plainLane = ForYouLane(DECK_SOURCE, listOf("fox"), FeedCursor(Query.newest(DECK_SOURCE)))
    private val page = List(5) { lanePost("fox", 0, it) }

    private fun ids(posts: List<Post>) = posts.map { it.id.sourcePostId.substringAfterLast('-').toInt() }

    private fun likeness(
        delayMs: Long = 0,
        fail: Boolean = false,
        delayFor: (Int) -> Long = { delayMs },
        best: (Int) -> List<Float>?,
    ) = object : PictureLikeness by PictureLikeness.None {
        val asked = mutableListOf<Int>()

        override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>): Map<String, List<Float>> {
            val index = ids(posts).single()
            asked += index
            delay(delayFor(index))
            check(!fail)
            return best(index)?.let { mapOf("codex" to it) }.orEmpty()
        }
    }

    @Test fun `the page is ordered by how much each post looks like the Codex and nothing is dropped`() = runTest {
        val scores = mapOf(0 to 0.82f, 1 to 0.95f, 2 to 0.90f, 3 to 0.80f, 4 to 0.93f)

        val ordered = codexLane.tasteOrdered(likeness { listOf(scores.getValue(it)) }, page)

        assertEquals(listOf(1, 4, 2, 0, 3), ids(ordered))
    }

    @Test fun `posts without evidence keep their tag order after the scored ones`() = runTest {
        val ordered = codexLane.tasteOrdered(likeness { if (it == 3) listOf(0.9f) else null }, page)

        assertEquals(listOf(3, 0, 1, 2, 4), ids(ordered))
    }

    @Test fun `no evidence at all keeps the tag order`() = runTest {
        assertEquals(ids(page), ids(codexLane.tasteOrdered(likeness { null }, page)))
    }

    @Test fun `Followed, Searches and Smart Codex pages are never analysed, since they have no stored pictures to compare with (ADR 0249)`() = runTest {
        listOf(FOLLOWED_CODEX_ID, SAVED_SEARCHES_CODEX_ID, ProfileLibraryIds.smartCodex("profile", "1")).forEach { virtual ->
            val asked = likeness { listOf(0.9f) }
            assertEquals(ids(page), ids(codexLane.copy(codexId = virtual).tasteOrdered(asked, page)))
            assertTrue(asked.asked.isEmpty())
        }
    }

    @Test fun `a likeness that fails keeps the tag order`() = runTest {
        assertEquals(ids(page), ids(codexLane.tasteOrdered(likeness(fail = true) { listOf(0.9f) }, page)))
    }

    @Test fun `a likeness that outlasts the bound keeps the tag order`() = runTest {
        val slow = likeness(delayMs = 4_000) { listOf(0.1f * it + 0.8f) }

        val ordered = codexLane.tasteOrdered(slow, page)

        assertEquals(ids(page), ids(ordered))
        assertEquals(TASTE_BOUND_MS, testScheduler.currentTime)
    }

    @Test fun `scores already read when the bound runs out still order the page (ADR 0249)`() = runTest {
        val scores = mapOf(0 to 0.82f, 1 to 0.80f, 2 to 0.95f)
        val slowAfterThree = likeness(delayFor = { if (it < 3) 1_000L else 10_000L }) { scores[it]?.let(::listOf) }

        val ordered = codexLane.tasteOrdered(slowAfterThree, page)

        assertEquals(listOf(2, 0, 1, 3, 4), ids(ordered))
        assertEquals(TASTE_BOUND_MS, testScheduler.currentTime)
    }

    @Test fun `the budget goes to posts the deck could still deal (ADR 0249)`() = runTest {
        val long = List(20) { lanePost("fox", 0, it) }
        val judge = likeness { index -> listOf(if (index == 14) 0.95f else 0.8f) }

        val ordered = codexLane.tasteOrdered(judge, long, eligible = { ids(listOf(it)).single() >= 5 })

        assertEquals((5..16).toList(), judge.asked)
        assertEquals(listOf(14) + (5..13).toList() + (15..16).toList() + (0..4).toList() + (17..19).toList(), ids(ordered).let { it })
    }

    @Test fun `only the first twelve posts are judged and the rest follow unchanged`() = runTest {
        val long = List(15) { lanePost("fox", 0, it) }
        val judge = likeness { index -> listOf(if (index == 11) 0.95f else 0.8f) }

        val ordered = codexLane.tasteOrdered(judge, long)

        assertEquals((0 until 12).toList(), judge.asked)
        assertEquals(listOf(11) + (0..10).toList() + listOf(12, 13, 14), ids(ordered))
    }

    @Test fun `a lane that is not from a Codex is left alone`() = runTest {
        val judge = likeness { listOf(0.9f) }

        assertEquals(ids(page), ids(plainLane.tasteOrdered(judge, page)))
        assertEquals(emptyList<Int>(), judge.asked)
    }
}
