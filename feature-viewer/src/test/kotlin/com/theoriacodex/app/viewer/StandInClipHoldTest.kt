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

    private val clip = ImageRef("https://cdn.test/preview.mp4", null, "video/mp4", isStandIn = true)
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

    @Test fun `a resolution that stops pending, as a failure does, releases the hold for good (ADR 0229)`() {
        val pending = mutableStateOf(true)
        val held = hold(mutableStateOf(listing), pending)
        compose.mainClock.advanceTimeBy(100)
        assertEquals(true, held())

        pending.value = false
        assertEquals(false, held())

        pending.value = true
        assertEquals(false, held())
    }

    @Test fun `a page off screen keeps its hold until it is first shown or preloaded, then ends on one deadline (ADR 0229)`() {
        val active = mutableStateOf(false)
        val held = hold(mutableStateOf(listing), active = active)
        compose.mainClock.advanceTimeBy(STAND_IN_CLIP_HOLD_MS * 3)
        assertEquals(true, held())

        active.value = true
        assertEquals(true, held())
        compose.mainClock.advanceTimeBy(STAND_IN_CLIP_HOLD_MS - 50)
        assertEquals(true, held())

        active.value = false
        assertEquals(true, held())
        compose.mainClock.advanceTimeBy(100)
        assertEquals(false, held())
    }

    @Test fun `a final video is never held (ADR 0229)`() {
        assertEquals(false, hold(mutableStateOf(resolved))())
    }

    @Test fun `a clip its listing marks as a stand-in is held whatever its source declares (ADR 0320)`() {
        val pixiv = testPost(SourceKey.PIXIV, "clip").copy(full = null, media = listOf(clip))

        assertEquals(true, hold(mutableStateOf(pixiv))())
    }

    @Test fun `a lone video with no full file is not a stand-in unless its listing says so (ADR 0320)`() {
        assertEquals(false, hold(mutableStateOf(listing.copy(media = listOf(clip.copy(isStandIn = false)))))())
    }

    private fun hold(
        post: MutableState<Post>,
        pending: MutableState<Boolean> = mutableStateOf(true),
        active: MutableState<Boolean> = mutableStateOf(true),
    ): () -> Boolean {
        var held: Boolean? = null
        compose.mainClock.autoAdvance = false
        compose.setContent { held = rememberStandInClipHold(post.value, post.value.media.first(), pending.value, active.value) }
        return {
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeByFrame()
            requireNotNull(held)
        }
    }
}
