package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SparsePostMergeTest {
    @Test fun `a gallery whose length was once read stays known when a feed lists it again without one`() {
        val listed = post(unknown = true)
        val read = post(unknown = false)

        assertFalse(mergeSparsePost(read, listed).galleryLengthUnknown)
        assertFalse(mergeSparsePost(listed, read).galleryLengthUnknown)
        assertTrue(mergeSparsePost(listed, listed).galleryLengthUnknown)
    }

    private fun post(unknown: Boolean) = Post(
        id = PostId(SourceKey.PIXIV, "1"), preview = ImageRef(null, null, null), full = null, pageUrl = null, width = null, height = null,
        canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null, galleryLengthUnknown = unknown,
    )
}
