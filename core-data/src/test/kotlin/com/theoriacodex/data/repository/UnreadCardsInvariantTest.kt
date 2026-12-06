package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.plusDistinctFiles
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class UnreadCardsInvariantTest {
    @get:Rule val temporary = TemporaryFolder()

    private val sources = listOf(SourceKey.PIXIV, SourceKey.IWARA, SourceKey.DANBOORU)

    private class Stores(val followed: Map<SourceKey, NewPostMarks>, val searches: NewPostMarks) {
        fun unread(): Set<String> = followed.flatMapTo(mutableSetOf()) { (source, marks) -> marks.newPostIds.map { PostId(source, it).markKey() } } +
            searches.newPostIds

        fun see(shown: Set<String>) = Stores(
            followed.mapValues { (source, marks) -> marks.seen { PostId(source, it).markKey() in shown } },
            searches.seen { it in shown },
        )
    }

    private fun post(id: PostId, hash: String?, picture: Long?) = Post(
        id = id,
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

    private fun Random.near(picture: Long): Long = (0 until nextInt(0, 5)).fold(picture) { value, _ -> value xor (1L shl nextInt(64)) }

    @Test
    fun `seeing or deciding any card leaves no unread mark for any loaded post, and a card shows unread when any copy is (ADR 0248)`() = runTest {
        repeat(300) { seed ->
            val random = Random(seed)
            val hashes = List(4) { "%032x".format(random.nextLong()) }
            val pictures = List(4) { random.nextLong() }
            val loaded = List(random.nextInt(2, 25)) { index ->
                val source = sources[random.nextInt(sources.size)]
                val hash = if (random.nextInt(3) == 0) null else hashes[random.nextInt(hashes.size)]
                val picture = if (random.nextInt(3) == 0) null else random.near(pictures[random.nextInt(pictures.size)])
                post(PostId(source, "p$index"), hash, picture)
            }
            var cards = emptyList<Post>()
            var rest = loaded
            while (rest.isNotEmpty()) {
                val page = random.nextInt(1, rest.size + 1)
                cards = cards.plusDistinctFiles(rest.take(page))
                rest = rest.drop(page)
            }
            val restored = FirstPageStore(File(temporary.newFolder(), "first.json"), StandardTestDispatcher(testScheduler)).run {
                save("search", cards)
                load("search")
            }
            assertEquals("seed $seed", cards.map { it.id to it.copies }, restored.map { it.id to it.copies })

            val allKeys = loaded.mapTo(mutableSetOf()) { it.id.markKey() }
            val cardKeys = cards.map { it.markKeys() }
            assertEquals("seed $seed: every loaded post belongs to exactly one card", allKeys.toList().sorted(), cardKeys.flatten().sorted())

            val unreadKeys = allKeys.filterTo(mutableSetOf()) { random.nextBoolean() }
            val stores = Stores(
                sources.associateWith { source ->
                    val own = unreadKeys.filter { it.startsWith("${source.id}:") }.map { it.substringAfter(':') }
                    val seenIds = loaded.filter { it.id.source == source && it.id.markKey() !in unreadKeys }.map { it.id.sourcePostId }
                    NewPostMarks(seenPostIds = seenIds, latestPostIds = own + seenIds)
                },
                NewPostMarks(
                    seenPostIds = allKeys.filter { it !in unreadKeys }.toList(),
                    latestPostIds = allKeys.toList(),
                ),
            )
            val shownUnread = stores.unread()
            cards.forEach { card ->
                assertEquals("seed $seed", card.markKeys().any { it in shownUnread }, card.isUnread(shownUnread))
            }

            val shown = cards.filter { random.nextBoolean() }
            val after = stores.see(shown.seenMarkKeys())
            val untouched = cards - shown.toSet()
            assertTrue("seed $seed: seen cards are clean", shown.none { card -> card.markKeys().any { it in after.unread() } })
            assertEquals(
                "seed $seed: other cards keep their marks",
                untouched.flatMap { it.markKeys() }.filter { it in shownUnread }.toSet(),
                untouched.flatMap { it.markKeys() }.filter { it in after.unread() }.toSet(),
            )

            val everything = stores.see(cards.seenMarkKeys())
            assertEquals("seed $seed: nothing loaded stays unread", emptySet<String>(), everything.unread() intersect allKeys)
        }
    }
}
