package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.foldedByFile
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AbsorbedMarksInvariantTest {
    private val creators = listOf(SourceKey.PIXIV, SourceKey.IWARA, SourceKey.DANBOORU).map {
        CreatorProfile(it, "Artist", it.id, uploadsQuery = "user:${it.id}")
    }

    private fun post(id: PostId, hash: String?) = Post(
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
        creatorProfiles = listOf(creators.first { it.source == id.source }),
    )

    private enum class Mark { NONE, SEEN, UNREAD }

    @Test
    fun `after any load no copy stays new, and a file with something new keeps exactly one new card whichever order loads it (ADR 0248)`() {
        repeat(400) { seed ->
            val random = Random(seed)
            val files = List(random.nextInt(1, 6)) { "%032x".format(random.nextLong()) }
            val loaded = (0 until random.nextInt(2, 14)).map { index ->
                val source = creators[random.nextInt(creators.size)].source
                post(PostId(source, "p$index"), files.getOrNull(random.nextInt(files.size + 1)))
            }
            val marks = loaded.associate { it.id to Mark.entries[random.nextInt(3)] }
            val hasSeen = marks.values.any { it == Mark.SEEN }

            fun follows() = creators.map { creator ->
                val own = loaded.filter { it.id.source == creator.source }.map { it.id.sourcePostId }
                val unread = own.filter { marks.getValue(PostId(creator.source, it)) == Mark.UNREAD }
                FollowedCreator(
                    creator, creator.source.id,
                    seenPostIds = own.filter { marks.getValue(PostId(creator.source, it)) == Mark.SEEN },
                    latestPostIds = own.filter { marks.getValue(PostId(creator.source, it)) != Mark.NONE },
                    checkedAtEpochMs = 1,
                    unannouncedPostIds = unread.filter { random.nextBoolean() },
                )
            }

            var state = follows()
            var searches = mapOf(
                "s" to NewPostMarks(
                    seenPostIds = loaded.filter { marks.getValue(it.id) == Mark.SEEN }.map { it.id.markKey() },
                    latestPostIds = loaded.filter { marks.getValue(it.id) != Mark.NONE }.map { it.id.markKey() },
                    checkedAtEpochMs = 1,
                ),
            )
            val seenBefore = state.map { it.seenPostIds }

            repeat(2) { load ->
                val fold = loaded.shuffled(random).foldedByFile()
                val shown = fold.kept.map { it.id }.toSet()
                assertEquals("seed $seed: cards and absorbed ids partition the load", loaded.map { it.id }.toSet(), shown + fold.absorbed.keys)
                assertTrue("seed $seed: no id is both", shown.none { it in fold.absorbed })

                state = state.absorbing(fold.absorbed)
                searches = searches.absorbing(fold.absorbed)

                val unreadFollowed = state.unreadKeys()
                val unreadSearched = searches.values.flatMapTo(mutableSetOf()) { it.newPostIds }
                assertEquals("seed $seed load $load: no copy stays new", emptySet<String>(), fold.absorbed.keys.map { it.markKey() }.toSet() intersect (unreadFollowed + unreadSearched))
                assertEquals("seed $seed: seen marks are never written", seenBefore, state.map { it.seenPostIds })

                if (load == 1 && !hasSeen) {
                    val groups = loaded.groupBy { it.contentHash }.filterKeys { it != null }.values
                    groups.forEach { group ->
                        if (group.any { marks.getValue(it.id) == Mark.UNREAD }) {
                            val card = fold.kept.first { kept -> kept.id in group.map { it.id } }
                            assertTrue("seed $seed: the file's card is new", card.id.markKey() in unreadFollowed)
                        }
                    }
                }
            }
            state = state.absorbing(emptyMap())
            assertEquals("seed $seed: dropping nothing changes nothing", state, state.absorbing(emptyMap()))
        }
    }

    private fun List<FollowedCreator>.unreadKeys() = flatMapTo(mutableSetOf()) { follow -> follow.newPostIds.map { it.markKey() } }
}
