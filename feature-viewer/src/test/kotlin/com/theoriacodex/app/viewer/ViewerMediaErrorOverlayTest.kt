package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.source.LocalSourceHealth
import com.theoriacodex.app.source.SourceHealth
import com.theoriacodex.app.viewer.state.ViewerMediaError
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.HostOutageKind
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerMediaErrorOverlayTest {
    @get:Rule val compose = createComposeRule()

    private val key = ViewerMediaKey(PostId(SourceKey.IWARA, "1"), 0)
    private val passes = MutableSharedFlow<SourceKey>(extraBufferCapacity = 1)
    private val verified = mutableListOf<SourceKey>()
    private var retries = 0

    @Test
    fun `a challenged source offers verification whatever the failure said, then retries once it passes`() {
        val health = SourceHealth(
            issues = mapOf(SourceKey.IWARA to HostOutageKind.CHALLENGE),
            passes = passes,
            verify = { verified += it },
        )
        compose.setContent {
            CompositionLocalProvider(LocalSourceHealth provides health) {
                ViewerMediaErrorOverlay(ViewerMediaError.Recoverable(key, "Iwara request failed (403)")) { retries++ }
            }
        }

        compose.onNodeWithText("Iwara needs browser verification").assertExists()
        compose.onNodeWithText("Verify in browser").performClick()
        assertEquals(listOf(SourceKey.IWARA), verified)
        assertEquals(0, retries)

        passes.tryEmit(SourceKey.IWARA)
        compose.waitForIdle()
        assertEquals(1, retries)
    }

    @Test
    fun `an unchallenged source keeps its own message and retry`() {
        compose.setContent {
            ViewerMediaErrorOverlay(ViewerMediaError.Recoverable(key, "Could not load image")) { retries++ }
        }

        compose.onNodeWithText("Could not load image").assertExists()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }
}
