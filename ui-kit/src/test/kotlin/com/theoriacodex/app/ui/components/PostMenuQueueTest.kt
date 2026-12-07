package com.theoriacodex.app.ui.components

import androidx.compose.runtime.mutableStateOf
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class PostMenuQueueTest {
    private val image = ImageRef(url = "https://example.test/a.jpg", localPath = null, mime = "image/jpeg")
    private val post = Post(
        id = PostId(SourceKey.PIXIV, "a"),
        preview = image,
        full = image,
        media = listOf(image),
        pageUrl = null,
        width = 100,
        height = 100,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )

    @Test fun `a queued post can still be moved to the front or the back, or taken off the queue (ADR 0260)`() {
        val actions = PostMenuActions(queuedPostIds = mutableStateOf(setOf(post.id)), playNext = {}, addToQueue = {})
        assertEquals(listOf("Play next", "Add to queue", "Remove from queue"), actions.queueFor(post).map { it.label })
        assertEquals(listOf("Play next", "Add to queue"), PostMenuActions(playNext = {}, addToQueue = {}).queueFor(post).map { it.label })
    }
}
