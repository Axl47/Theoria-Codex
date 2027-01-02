package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.drawable.ColorDrawable
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.viewer.ViewerOwnerTestData.image
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchRequest
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerDecodedPrefetchTest {
    @After fun resetCoil() = Coil.reset()

    @Test fun `a neighbour whose decoded picture left memory is decoded again, and one still held is not`() = runTest {
        val started = mutableListOf<ViewerMediaKey>()
        var held = true
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = object : ViewerMediaPrefetcher {
                override suspend fun prefetch(
                    session: ViewerSessionIdentity, media: ViewerMediaState, request: ViewerPrefetchRequest,
                    role: StateFlow<AdmissionRole>, hold: suspend () -> Unit,
                ): ViewerPrefetchResult {
                    started += media.key
                    return ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, decoded = request.decode)
                }

                override fun keepsDecoded(media: ViewerMediaState, request: ViewerPrefetchRequest) = held
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("evicted", listOf(post("pages", media = listOf(image("0.jpg"), image("1.jpg"))))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { it.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        fun queue() {
            owner.onAction(viewerPrefetchAction(owner.state.value.pages, current = keys[0], swipeTarget = null))
            runCurrent()
        }

        queue()
        queue()
        assertEquals(listOf(keys[1]), started)
        held = false
        queue()
        assertEquals(listOf(keys[1], keys[1]), started)
        owner.clearSession()
    }

    @Test fun `the next page also warms the sharper rendition its screen asks for, never the original`() = runTest {
        val ref = ImageRef("https://example.test/original.jpg", null, "image/jpeg", progressiveUrls = listOf(SMALL, LARGE))
        assertEquals(listOf(SMALL, LARGE), warmed(ref, warmsSharper = true))
        assertEquals(listOf(SMALL), warmed(ref, warmsSharper = false))
        assertEquals(listOf(SMALL), warmed(ref.copy(url = LARGE), warmsSharper = true))
    }

    private suspend fun warmed(ref: ImageRef, warmsSharper: Boolean): List<String> {
        val asked = mutableListOf<String>()
        installDrawableLoader { location -> asked += location; ColorDrawable() }
        val media = ViewerMediaState(ViewerMediaKey(PostId(SourceKey.PIXIV, "1"), 0), ref, ViewerMediaKind.IMAGE, SMALL)
        prefetchViewerMedia(
            ApplicationProvider.getApplicationContext<Application>(), media, VideoQuality.AUTO, metered = false, warmsSharper = warmsSharper,
        )
        return asked
    }

    private companion object {
        const val SMALL = "https://example.test/small.jpg"
        const val LARGE = "https://example.test/large.jpg"
    }
}
