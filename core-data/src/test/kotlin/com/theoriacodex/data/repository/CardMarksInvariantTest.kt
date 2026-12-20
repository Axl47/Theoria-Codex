package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.FileGroups
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.groupedByFile
import com.theoriacodex.domain.model.withCopies
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardMarksInvariantTest {
    private enum class Mark { NEW, SEEN, NONE }

    private val sources = listOf(SourceKey.PIXIV, SourceKey.DANBOORU, SourceKey.GELBOORU)

    private fun List<Post>.loadedInPages(random: Random): FileGroups {
        var groups = FileGroups(emptyList(), emptyList(), emptyMap())
        var rest = this
        while (rest.isNotEmpty()) {
            val page = rest.take(random.nextInt(1, rest.size + 1))
            rest = rest.drop(page.size)
            val answer = page.groupedByFile()
            groups = (groups.kept + groups.folded + answer.kept + answer.folded).groupedByFile()
        }
        return groups
    }

    @Test
    fun `a card whose file was seen as another post known elsewhere is not new, and its own mark stays (ADR 0248)`() {
        val card = repositoryTestPost("card")
        val elsewhere = repositoryTestPost("elsewhere", source = SourceKey.DANBOORU)
        val news = setOf(card.id.markKey())
        val cards = CardMarks(emptyMap(), news, setOf(elsewhere.id.markKey()), mapOf(card.id to setOf(elsewhere.id)))

        assertTrue(cards.tracked(card.id))
        assertFalse(cards.isNew(card.id))
        assertEquals(0, cards.newCount(listOf(card.id)))
        assertTrue(CardMarks(emptyMap(), news, emptySet(), mapOf(card.id to setOf(elsewhere.id))).isNew(card.id))
    }

    @Test
    fun `one new card per file with a new copy and none seen, and clearing a card clears every copy (ADR 0248)`() {
        repeat(400) { seed ->
            val random = Random(seed)
            val files = List(random.nextInt(1, 5)) { "%032x".format(random.nextLong()) }
            val loaded = (0 until random.nextInt(1, 16)).map { index ->
                repositoryTestPost("p$index", source = sources[random.nextInt(sources.size)]).copy(contentHash = files.getOrNull(random.nextInt(files.size + 1)))
            }
            val unloaded = (0 until random.nextInt(0, 3)).map { repositoryTestPost("gone$it") }
            val marks = (loaded + unloaded).associate { it.id.markKey() to Mark.entries[random.nextInt(Mark.entries.size)] }
            val news = marks.filterValues { it == Mark.NEW }.keys
            val seen = marks.filterValues { it == Mark.SEEN }.keys
            val groups = loaded.shuffled(random).loadedInPages(random)
            val copiesBefore = groups.copies.mapValues { it.value.toSet() }
            val newsBefore = news.toSet()
            val seenBefore = seen.toSet()
            val cards = CardMarks(groups.copies, news, seen)

            val byFile = loaded.groupBy { it.contentHash ?: it.id.markKey() }.values.map { file -> file.map { it.id.markKey() }.toSet() }
            val newFiles = byFile.filter { file -> file.any { it in news } && file.none { it in seen } }
            val newCards = groups.kept.filter { cards.isNew(it.id) }
            assertEquals("seed $seed: one new card per new file", newFiles.size, newCards.size)
            newFiles.forEach { file ->
                assertEquals("seed $seed: exactly one card stands for $file", 1, newCards.count { it.id.markKey() in file })
            }
            val orphans = unloaded.count { it.id.markKey() in news }
            assertEquals("seed $seed: a folded file counts once", newFiles.size + orphans, cards.newCount(groups.kept.map { it.id }))

            groups.kept.filter { cards.tracked(it.id) }.forEach { card ->
                val cleared = setOf(card.id).withCopies(groups.copies).mapTo(HashSet()) { it.markKey() }
                val after = CardMarks(groups.copies, news - cleared, seen + cleared)
                val group = (groups.copies[card.id].orEmpty() + card.id).map { it.markKey() }
                assertTrue("seed $seed: no copy of ${card.id} stays new", group.none { it in news - cleared })
                assertFalse("seed $seed: ${card.id} is no longer new", after.isNew(card.id))
            }

            assertEquals("seed $seed: copies untouched", copiesBefore, groups.copies)
            assertEquals("seed $seed: news untouched", newsBefore, news)
            assertEquals("seed $seed: seen untouched", seenBefore, seen)
        }
    }
}
