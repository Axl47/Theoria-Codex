package com.theoriacodex.app.recommend

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CodexLaneSeedTest {
    private val enabled = listOf(SourceKey.GELBOORU, SourceKey.DANBOORU, SourceKey.PIXIV)

    private fun seed(
        posts: List<Post>,
        affinity: TagAffinityInputs = TagAffinityInputs.Empty,
        selected: SourceKey? = null,
        sources: List<SourceKey> = enabled,
    ) = codexLaneSeed("profile", "codex", "Foxes", posts, affinity, sources, selected)

    @Test
    fun `the two most shared tags of each of the two biggest sources become lanes`() {
        val posts = listOf(
            post(SourceKey.GELBOORU, "a", "fox", "snow", "tree"),
            post(SourceKey.GELBOORU, "b", "fox", "snow"),
            post(SourceKey.GELBOORU, "c", "fox", "moon"),
            post(SourceKey.DANBOORU, "d", "wolf", "snow"),
            post(SourceKey.DANBOORU, "e", "wolf", "night"),
            post(SourceKey.PIXIV, "f", "bird"),
        )

        val seeded = seed(posts)

        assertEquals(
            listOf(
                CodexLaneTag(SourceKey.GELBOORU, "fox"), CodexLaneTag(SourceKey.GELBOORU, "snow"),
                CodexLaneTag(SourceKey.DANBOORU, "wolf"), CodexLaneTag(SourceKey.DANBOORU, "snow"),
            ),
            seeded?.lanes,
        )
        assertEquals("Foxes", seeded?.name)
        assertEquals("codex", seeded?.codexId)
    }

    @Test
    fun `a tag on a single post and a tag every post shares both count`() {
        val posts = listOf(post(SourceKey.GELBOORU, "a", "fox", "solo"))

        assertEquals(listOf("fox", "solo"), seed(posts)?.lanes?.map(CodexLaneTag::tag))
    }

    @Test
    fun `file tags, image text tags and tags the user's history marks universal are never seeds (ADR 0248)`() {
        val posts = listOf(post(SourceKey.GELBOORU, "a", "highres", "watermark", "common", "fox"), post(SourceKey.GELBOORU, "b", "highres", "common"))
        val affinity = TagAffinityInputs(
            watchedBySource = mapOf(SourceKey.GELBOORU to 100L),
            watchedByTag = mapOf(SourceKey.GELBOORU to mapOf("common" to 90L)),
        )

        assertEquals(listOf("fox"), seed(posts, affinity)?.lanes?.map(CodexLaneTag::tag))
    }

    @Test
    fun `the selected source narrows the seed and a disabled source is never used`() {
        val posts = listOf(post(SourceKey.GELBOORU, "a", "fox"), post(SourceKey.DANBOORU, "b", "wolf"), post(SourceKey.PIXIV, "c", "bird"))

        assertEquals(listOf(SourceKey.DANBOORU), seed(posts, selected = SourceKey.DANBOORU)?.lanes?.map(CodexLaneTag::source))
        assertNull(seed(posts, selected = SourceKey.DANBOORU, sources = listOf(SourceKey.GELBOORU)))
        assertEquals(listOf(SourceKey.GELBOORU), seed(posts, sources = listOf(SourceKey.GELBOORU))?.lanes?.map(CodexLaneTag::source))
    }

    @Test
    fun `no posts or no usable tag gives no seed`() {
        assertNull(seed(emptyList()))
        assertNull(seed(listOf(post(SourceKey.GELBOORU, "a"), post(SourceKey.GELBOORU, "b", "highres"))))
    }

    private fun post(source: SourceKey, id: String, vararg tags: String) = Post(
        id = PostId(source, id), preview = ImageRef(null, null, null), full = null,
        pageUrl = null, width = null, height = null, canonicalTags = tags.toList(), rawTags = emptyList(),
        authorName = null, createdAtEpochMs = null,
    )
}
