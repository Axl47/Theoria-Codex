package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerImageRetryTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a retry loads a failed image again even when its address is unchanged`() {
        val log = installFailingLoader()
        val post = ViewerOwnerTestData.post("1")
        var generation by mutableLongStateOf(0L)
        val failures = mutableListOf<String>()
        compose.setContent {
            ViewerImageRenderer(
                post = post, media = post.media.single(), key = ViewerMediaKey(post.id, 0), animated = false,
                modifier = Modifier.size(100.dp), mediaModifier = Modifier,
                controls = ViewerRendererControls.feedCard(isActive = true).copy(loadGeneration = generation),
                events = ViewerRendererEvents.feedCard {}.copy(onError = { failures += it }),
                imageSession = ViewerImageSession(), onImageRecovery = null,
            )
        }
        compose.waitUntilSettled { failures.size == 1 }
        val firstAttempt = log.started.size

        generation += 1
        compose.waitUntilSettled { failures.size == 2 }

        assertTrue(log.started.size > firstAttempt)
        assertEquals(setOf(post.media.single().url), log.started.toSet())
    }
}
