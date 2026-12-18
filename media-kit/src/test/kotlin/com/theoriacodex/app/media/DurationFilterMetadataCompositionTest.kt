package com.theoriacodex.app.media

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilWithoutIdling
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DurationFilterMetadataCompositionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `an equal copy of the list stays prepared`() {
        var posts by mutableStateOf(listOf(testPost(sourcePostId = "a"), testPost(sourcePostId = "b")), referentialEqualityPolicy())
        var metadata: DurationFilterMetadata? = null
        compose.setContent { metadata = rememberDurationFilterMetadata(posts, MediaDurationStates.EMPTY, active = true) }
        compose.waitUntilWithoutIdling(5_000) { metadata?.isPrepared == true }

        compose.runOnIdle { posts = posts.toList() }
        compose.waitForIdle()

        assertTrue(metadata!!.isPrepared)
        assertFalse(metadata!!.blocksPaging)
    }
}
