package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.viewer.ViewerOwnerTestData.image
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.queue
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerViewModelUgoiraPrefetchTest {
    @Test
    fun `a neighbour Ugoira already downloading keeps going when its page opens and is promoted to the open page's priority (ADR 0239)`() = runTest {
        val finish = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var ugoiraRole: StateFlow<AdmissionRole>? = null
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, role, _ ->
                if (media.kind == ViewerMediaKind.UGOIRA) {
                    ugoiraRole = role
                    try { finish.await() } catch (stop: CancellationException) { cancelled.complete(Unit); throw stop }
                }
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        val ugoira = ImageRef(url = "https://example.test/1.zip", localPath = null, mime = PIXIV_UGOIRA_MIME)
        owner.replaceSession(session("ugoira-current", listOf(post("gallery", media = listOf(image("0.jpg"), ugoira, image("2.jpg"))))))
        val session = requireNotNull(owner.state.value.session)
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(queue(keys[1], keys[2]))
        runCurrent()
        assertNotEquals(AdmissionRole.ACTIVE, requireNotNull(ugoiraRole).value)

        owner.onAction(ViewerAction.SelectMedia(1))
        owner.onAction(queue(keys[2], keys[0]))
        runCurrent()

        assertFalse(cancelled.isCompleted)
        assertEquals(AdmissionRole.ACTIVE, requireNotNull(ugoiraRole).value)
        finish.complete(Unit)
        runCurrent()
        assertFalse(cancelled.isCompleted)
    }
}
