package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoSaveMatchingPinTest {
    @Test
    fun `auto-save keeps each source's own tag spelling rules (ADR 0258)`() {
        val cases = listOf(
            Triple(SourceKey.GELBOORU, listOf("a__b"), "a_b"),
            Triple(SourceKey.GELBOORU, listOf("o_o"), "o o"),
            Triple(SourceKey.GELBOORU, listOf("rock_&amp;_roll"), "rock_&_roll"),
            Triple(SourceKey.GELBOORU, listOf("Blue_Sky"), "blue sky"),
            Triple(SourceKey.PIXIV, listOf("blue_sky"), "Blue Sky"),
            Triple(SourceKey.PIXIV, listOf("a__b"), "a b"),
            Triple(SourceKey.PIXIV, listOf("-sketch"), "sketch"),
            Triple(SourceKey.DANBOORU, emptyList(), "cat"),
        )
        val rendered = cases.map { (source, canonical, rule) ->
            val post = Post(
                id = PostId(source, "1"), preview = ImageRef(null, null, null), full = null, pageUrl = null, width = null,
                height = null, canonicalTags = canonical, rawTags = listOf("cat"), authorName = null, createdAtEpochMs = null,
            )
            CodexLikesPolicy.postMatchesAutomaticTagGroups(post, listOf(CodexAutomaticTag(source, rule)))
        }

        assertEquals(listOf(false, true, true, true, true, true, false, false), rendered)
    }
}
