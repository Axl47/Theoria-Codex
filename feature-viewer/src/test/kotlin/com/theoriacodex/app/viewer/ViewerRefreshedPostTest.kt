package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerRefreshedPostTest {
    @get:Rule val compose = createComposeRule()
    private val session = ViewerSessionIdentity("refreshed")
    private lateinit var state: ViewerTestState
    private var ready = 0

    @Test fun `a picture on screen stays ready when the post's refresh returns the same file`() {
        val still = ImageRef(picture("still"), null, "image/png")
        show(post(still))
        refresh(post(still).copy(title = "Refreshed"))
        assertEquals("a painted picture does not load again", 1, ready)
        refresh(post(still.copy(width = 40, height = 60)))
    }

    @Test fun `a picture on screen reports again when the refresh lists its file first`() {
        val sharp = picture("sharp")
        show(post(ImageRef(sharp, null, "image/png", progressiveUrls = listOf(picture("soft")))))
        compose.waitUntilSettled(5_000) { ready == 2 }
        refresh(post(ImageRef(sharp, null, "image/png")))
    }

    @Test fun `a picture on screen still sharpens when the refresh adds a larger file`() {
        val soft = picture("soft")
        show(post(ImageRef(soft, null, "image/png")))
        refresh(post(ImageRef(picture("sharp"), null, "image/png", progressiveUrls = listOf(soft))))
        compose.waitUntilSettled(5_000) { ready >= 3 }
    }

    private fun refresh(post: Post) {
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, post)) }
        compose.waitUntilSettled(5_000) { state.value.currentMedia?.ready == true }
    }

    private fun post(ref: ImageRef): Post = testPost(sourcePostId = "refreshed").copy(preview = ref, full = ref, media = listOf(ref))

    private fun picture(name: String): String {
        val file = File(ApplicationProvider.getApplicationContext<Application>().cacheDir, "$name-${System.nanoTime()}.png")
        file.outputStream().use { Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file.toURI().toString()
    }

    private fun show(post: Post) {
        state = ViewerTestState(createViewerUiState(session, listOf(post)))
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value, chrome = state.chrome,
                    host = ViewerScreenHost(onAction = { action ->
                        if (action is ViewerAction.MediaReady) ready += 1
                        state.onAction(action)
                    }),
                )
            }
        }
        compose.waitUntilSettled(5_000) { state.value.currentMedia?.ready == true }
    }
}
