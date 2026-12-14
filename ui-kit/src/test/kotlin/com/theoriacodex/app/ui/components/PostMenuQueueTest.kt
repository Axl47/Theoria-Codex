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
    private val state = mutableStateOf(emptyList<Post>())
    private val queue = PostQueueActions(
        posts = state,
        playNext = { post -> state.value = listOf(post) + state.value.filterNot { it.id == post.id } },
        add = { post -> state.value = state.value.filterNot { it.id == post.id } + post },
        remove = { null },
    )
    private val actions = PostMenuActions(queue = queue)

    private fun post(id: String) = Post(
        id = PostId(SourceKey.PIXIV, id),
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

    @Test fun `a queued post is never offered for adding again (ADR 0260)`() {
        assertEquals(listOf("Play next", "Add to queue"), actions.queueFor(post("a")).map { it.label })
        state.value = listOf(post("a"), post("b"))
        assertEquals(emptyList<String>(), actions.queueFor(post("a")).map { it.label })
        assertEquals(listOf("Play next"), actions.queueFor(post("b")).map { it.label })
    }
}
