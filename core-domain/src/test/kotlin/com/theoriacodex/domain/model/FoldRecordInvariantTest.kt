package com.theoriacodex.domain.model

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldRecordInvariantTest {
    private fun post(id: String, hash: String?, picture: Long? = null) = Post(
        id = PostId(SourceKey.DANBOORU, id),
        preview = ImageRef(url = null, localPath = null, mime = null),
        full = null,
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
        contentHash = hash,
        pictureHash = picture,
    )

    private fun List<Post>.loadedInPages(random: Random): FileGroups {
        var groups = FileGroups(emptyList(), emptyList(), emptyMap())
        var rest = this
        while (rest.isNotEmpty()) {
            val page = rest.take(random.nextInt(1, rest.size + 1))
            rest = rest.drop(page.size)
            val answer = page.groupedByFile()
            val folded = groups.folded.map { it.id }.toSet()
            groups = (groups.kept + groups.folded + answer.kept + answer.folded).groupedByFile()
            assertTrue("a folded post never comes back as a card", groups.kept.none { it.id in folded })
        }
        return groups
    }

    private fun assertCovers(seed: Int, loaded: List<Post>, groups: FileGroups) {
        val shown = groups.kept.map { it.id }.toSet()
        val hidden = groups.copies.values.flatten()
        assertEquals("seed $seed: cards and copies cover the load", loaded.map { it.id }.toSet(), shown + hidden)
        assertTrue("seed $seed: a copy is never a card", hidden.none { it in shown })
        assertEquals("seed $seed: each copy sits under one card", hidden.size, hidden.toSet().size)
        assertTrue("seed $seed: every record names a shown card", groups.copies.keys.all { it in shown })
        assertEquals("seed $seed: the folded posts are the recorded copies", hidden.toSet(), groups.folded.map { it.id }.toSet())
    }

    private fun assertRecords(seed: Int, loaded: List<Post>, groups: FileGroups) {
        assertCovers(seed, loaded, groups)
        val hashes = loaded.associate { it.id to it.contentHash }
        groups.copies.forEach { (card, cardCopies) ->
            assertTrue("seed $seed: a copy shares its card's file", cardCopies.all { hashes[it] == hashes[card] })
        }
    }

    @Test
    fun `whatever pages and branches a load arrives in, every copy stays recorded under the card that shows its file (ADR 0248)`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val files = List(random.nextInt(1, 5)) { "%032x".format(random.nextLong()) }
            val loaded = (0 until random.nextInt(1, 16)).map { post("p$it", files.getOrNull(random.nextInt(files.size + 1))) }
            val parts = loaded.shuffled(random).partition { random.nextBoolean() }.toList()
            val branches = parts.map { it.loadedInPages(random) }
            parts.zip(branches).forEach { (part, branch) -> assertRecords(seed, part, branch) }

            repeat(2) {
                val merged = (branches.flatMap { it.kept }.shuffled(random) + branches.flatMap { it.folded }).groupedByFile()
                assertRecords(seed, loaded, merged)
                assertEquals("seed $seed: one card per file", merged.kept.size, loaded.distinctByFile().size)
            }
        }
    }

    @Test
    fun `copies matched by picture alone stay recorded under some shown card through every fold (ADR 0248)`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val pictures = List(random.nextInt(1, 4)) { random.nextLong() }
            val loaded = (0 until random.nextInt(1, 16)).map { index ->
                val picture = pictures.getOrNull(random.nextInt(pictures.size + 1))?.let { it xor CHAIN[random.nextInt(CHAIN.size)] }
                post("p$index", null, picture)
            }
            val parts = loaded.shuffled(random).partition { random.nextBoolean() }.toList()
            val branches = parts.map { it.loadedInPages(random) }
            parts.zip(branches).forEach { (part, branch) -> assertCovers(seed, part, branch) }
            val merged = (branches.flatMap { it.kept }.shuffled(random) + branches.flatMap { it.folded }).groupedByFile()
            assertCovers(seed, loaded, merged)
            assertTrue("seed $seed: a folded post never comes back as a card", merged.kept.none { post -> branches.any { post in it.folded } })
        }
    }

    private companion object {
        val CHAIN = listOf(0L, 0x3L, 0x0FL, 0x3FL, 0xFFL)
    }
}
