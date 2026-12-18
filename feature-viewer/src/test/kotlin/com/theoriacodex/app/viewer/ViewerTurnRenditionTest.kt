package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.domain.model.ImageRef
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerTurnRenditionTest {
    @get:Rule val compose = createComposeRule()
    private val session = ViewerImageSession()

    @After fun resetLoader() = coil.Coil.reset()

    @Test fun `a still sample upgraded to an animation counts as moving (ADR 0254)`() {
        val media = show(sampleMoves = false, fullMoves = true)
        assertMoves(true, media)
    }

    @Test fun `an animated sample replaced by a still counts as still (ADR 0254)`() {
        val media = show(sampleMoves = true, fullMoves = false)
        assertMoves(false, media)
    }

    private fun assertMoves(expected: Boolean, media: ImageRef) {
        compose.waitUntil(5_000) { FULL in session.loadedLocations }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(expected, session.moves(ViewerMediaKind.IMAGE, media)) }
    }

    private fun show(sampleMoves: Boolean, fullMoves: Boolean): ImageRef {
        installDrawableLoader { location ->
            if (if (location == FULL) fullMoves else sampleMoves) AnimatedDrawable() else ColorDrawable()
        }
        val media = ImageRef(FULL, null, "image/webp", progressiveUrls = listOf("https://example.test/sample.webp"))
        val post = testPost(full = media, media = listOf(media))
        val controls = mutableStateOf(ViewerRendererControls(true, true, false, false, 1f, 0L, 0L))
        val events = viewerRendererEvents(null, ViewerMediaKey(post.id, 0), 0L, {}, {}, {})
        compose.setContent {
            MaterialTheme {
                ViewerImageRenderer(
                    post, media, ViewerMediaKey(post.id, 0), false, Modifier.size(200.dp), Modifier,
                    controls.value, events, session, null,
                )
            }
        }
        return media
    }

    private companion object {
        const val FULL = "https://example.test/full.webp"
    }
}
