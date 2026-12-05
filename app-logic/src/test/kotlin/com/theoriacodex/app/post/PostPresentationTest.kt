package com.theoriacodex.app.post

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class PostPresentationTest {
    @Test
    fun `a display title is the trimmed title unless it is missing, blank or the post id`() {
        val titles = mapOf(
            null to null,
            "   " to null,
            "  12345  " to null,
            "  A meaningful title  " to "A meaningful title",
        )

        assertEquals(titles, titles.mapValues { (title, _) -> post(title).displayTitleOrNull() })
    }

    private fun post(title: String?): Post = Post(
        id = PostId(source = SourceKey.GELBOORU, sourcePostId = "12345"),
        preview = ImageRef(url = null, localPath = null, mime = null),
        full = null,
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
        title = title,
    )
}
