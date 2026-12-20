package com.theoriacodex.app.viewer

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.EventListener
import coil.ImageLoader
import coil.request.ImageRequest
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerLocalGifPrefetchTest {
    @get:Rule val temporary = TemporaryFolder()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val coilRequests = AtomicInteger()

    @After fun resetCoil() = Coil.reset()

    @Test
    fun `a saved GIF the player streams from its file is reported warm by its length and never decoded by Coil (ADR 0336)`() = runTest {
        Coil.setImageLoader(ImageLoader.Builder(application).eventListener(object : EventListener {
            override fun onStart(request: ImageRequest) {
                coilRequests.incrementAndGet()
            }
        }).build())
        val saved = temporary.newFile("saved.gif").apply { writeBytes(ByteArray(GIF_BYTES)) }

        val warm = prefetchViewerMedia(application, gif(saved.absolutePath), VideoQuality.AUTO)
        val missing = prefetchViewerMedia(application, gif(temporary.root.resolve("missing.gif").absolutePath), VideoQuality.AUTO)
        val content = prefetchViewerMedia(application, gif("content://media/external/images/media/1"), VideoQuality.AUTO)

        assertEquals(ViewerPrefetchOutcome.WARMED, warm.outcome)
        assertEquals(GIF_BYTES.toLong(), warm.bytesCached)
        assertEquals(ViewerPrefetchOutcome.FAILED, missing.outcome)
        assertEquals(ViewerPrefetchOutcome.SKIPPED, content.outcome)
        assertEquals(0, coilRequests.get())
    }

    private fun gif(location: String) = ViewerMediaState(
        key = ViewerMediaKey(PostId(SourceKey.PIXIV, "1"), 0),
        ref = ImageRef(null, location, "image/gif"),
        kind = ViewerMediaKind.GIF,
        displayLocation = location,
    )

    private companion object {
        const val GIF_BYTES = 4096
    }
}
