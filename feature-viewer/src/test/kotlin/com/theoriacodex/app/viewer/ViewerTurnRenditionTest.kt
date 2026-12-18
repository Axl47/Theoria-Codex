package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.drawable.Animatable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.VideoQuality
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
internal class ViewerTurnRenditionTest(private val mime: String) {
    @get:Rule val compose = createComposeRule()
    private val upgrade = CompletableDeferred<Unit>()
    private var upgradeShown = false
    private val page = mutableStateOf(ImageRef(FULL, null, mime, progressiveUrls = listOf(SAMPLE), isAnimated = mime == "image/webp"))

    @After fun resetLoader() = coil.Coil.reset()

    @Test fun `a still sample upgraded to an animation stops offering page turns (ADR 0254)`() {
        show(sample = ColorDrawable(), full = AnimatedDrawable())
        assertTurnsOffered(true)
        upgrade()
        assertTurnsOffered(false)
    }

    @Test fun `an animated sample replaced by a still offers page turns again (ADR 0254)`() {
        show(sample = AnimatedDrawable(), full = ColorDrawable())
        assertTurnsOffered(false)
        upgrade()
        assertTurnsOffered(true)
    }

    @Test fun `refreshed metadata on the shown picture keeps its motion verdict (ADR 0254)`() {
        val animatedKind = mime == "image/webp"
        val decoded = if (animatedKind) ColorDrawable() else AnimatedDrawable()
        show(sample = decoded, full = decoded)
        assertTurnsOffered(animatedKind)
        page.value = page.value.copy(thumbnailUrl = "https://example.test/thumb.jpg")
        assertTurnsOffered(animatedKind)
    }

    @Test fun `a type that arrives for the shown picture keeps its motion verdict (ADR 0254)`() {
        page.value = ImageRef("https://example.test/picture", null, null)
        show(sample = AnimatedDrawable(), full = AnimatedDrawable())
        assertTurnsOffered(false)
        page.value = page.value.copy(mime = mime)
        assertTurnsOffered(false)
    }

    @Test fun `a still cover resolved into a GIF drops the cover's verdict (ADR 0254)`() {
        show(sample = ColorDrawable(), full = ColorDrawable())
        assertTurnsOffered(true)
        page.value = ImageRef("https://example.test/page.gif", null, "image/gif")
        assertTurnsOffered(false)
    }

    private fun upgrade() {
        upgrade.complete(Unit)
        compose.waitUntilSettled(5_000) { upgradeShown }
    }

    private fun assertTurnsOffered(expected: Boolean) {
        compose.waitForIdle()
        val labels = compose.onNodeWithContentDescription("Media actions").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(expected, "Next page" in labels)
    }

    private fun show(sample: Drawable, full: Drawable) {
        installDrawableLoader { location ->
            if (location != FULL) return@installDrawableLoader sample
            upgrade.await()
            upgradeShown = true
            full
        }
        val post = testPost(full = page.value, media = listOf(page.value, page.value))
        val events = viewerRendererEvents(null, ViewerMediaKey(post.id, 0), 0L, {}, {}, {})
        val controls = ViewerRendererControls(true, true, false, false, 1f, 0L, 0L)
        val transform = mutableStateOf(ViewerTransformState())
        val session = ViewerImageSession()
        compose.setContent {
            MaterialTheme {
                ViewerMediaPage(
                    post, page.value, 0, controls, events, transform, { transform.value = it },
                    ViewerMediaLayout(false, false, false), ViewerVideoOptions(VideoQuality.AUTO, null, null, "Unavailable", false),
                    ViewerVideoPositions(), null, session, null, {}, {}, {}, null,
                    pageTurn = ViewerPageTurn(GalleryReadingMode.LEFT_TO_RIGHT, true) {},
                )
            }
        }
        compose.waitForIdle()
    }

    private class AnimatedDrawable : ColorDrawable(), Animatable {
        override fun start() = Unit
        override fun stop() = Unit
        override fun isRunning() = true
    }

    companion object {
        private const val FULL = "https://example.test/full.webp"
        private const val SAMPLE = "https://example.test/sample.webp"

        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun mimes() = listOf("image/jpeg", "image/webp")
    }
}
