package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerPageShape
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchRequest
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerShapePrefetchTest {
    @Test
    fun `a decoded prefetch records the page shape only when asked to (ADR 0342)`() = runTest {
        val shape = ViewerPageShape(2f, moves = false)
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, _, _, _, _ ->
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, decoded = true, shape = shape)
            },
            scopeOverride = this,
        )
        val media = (0..2).map { ImageRef("https://example.test/$it.jpg", null, "image/jpeg") }
        val post = Post(
            id = PostId(SourceKey.NHENTAI, "shapes"), preview = media.first(), full = media.first(), pageUrl = null, width = 40,
            height = 60, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null, media = media,
        )
        owner.replaceSession(ViewerSession(listOf(post), ViewerLaunchContext("query", 0, ViewerStreamSource.SEARCH, 0), sessionId = "shapes"))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))

        owner.onAction(
            ViewerAction.QueuePrefetch(
                listOf(
                    ViewerPrefetchRequest(keys[1], distance = 1, decode = true, recordShape = true),
                    ViewerPrefetchRequest(keys[2], distance = 1, decode = true),
                ),
            ),
        )
        runCurrent()

        assertEquals(listOf(null, shape, null), owner.state.value.currentPage?.media.orEmpty().map { item -> item.shape })
    }
}
