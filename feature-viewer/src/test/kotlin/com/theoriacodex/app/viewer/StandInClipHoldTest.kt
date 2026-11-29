package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StandInClipHoldTest {
    @get:Rule val compose = createComposeRule()

    private val clip = ImageRef("https://cdn.test/preview.mp4", null, "video/mp4")
    private val full = ImageRef("https://cdn.test/full.mp4", null, "video/mp4")
    private val listing = testPost(SourceKey.RULE34VIDEO, "kvs").copy(full = null, media = listOf(clip))
    private val resolved = listing.copy(full = full, media = listOf(full))

    @Test fun `a stand-in clip waits for its full video up to the hold, then starts as before (ADR 0229)`() {
        val held = hold(mutableStateOf(listing))

        compose.mainClock.advanceTimeBy(STAND_IN_CLIP_HOLD_MS - 50)
        assertEquals(true, held())
        compose.mainClock.advanceTimeBy(100)
        assertEquals(false, held())
    }

    @Test fun `a resolution inside the hold releases it at once (ADR 0229)`() {
        val post = mutableStateOf(listing)
        val held = hold(post)
        compose.mainClock.advanceTimeBy(100)
        assertEquals(true, held())

        post.value = resolved

        assertEquals(false, held())
    }

    @Test fun `a failed resolution releases the hold at once and the clip starts (ADR 0229)`() {
        val failed = mutableStateOf(false)
        val held = hold(mutableStateOf(listing), failed)
        compose.mainClock.advanceTimeBy(100)
        assertEquals(true, held())

        failed.value = true

        assertEquals(false, held())
    }

    @Test fun `a final video is never held (ADR 0229)`() {
        assertEquals(false, hold(mutableStateOf(resolved))())
    }

    private fun hold(post: MutableState<Post>, failed: MutableState<Boolean> = mutableStateOf(false)): () -> Boolean {
        var held: Boolean? = null
        compose.mainClock.autoAdvance = false
        compose.setContent { held = rememberStandInClipHold(post.value, failed.value) }
        return {
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeByFrame()
            requireNotNull(held)
        }
    }
}
