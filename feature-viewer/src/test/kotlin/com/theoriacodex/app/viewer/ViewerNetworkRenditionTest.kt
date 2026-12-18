package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.MediaNetworkOwner
import com.theoriacodex.app.media.rememberMediaNetworkMetered
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.VideoVariant
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerNetworkRenditionTest.NetworkApplication::class)
class ViewerNetworkRenditionTest {
    @get:Rule val compose = createComposeRule()

    class NetworkApplication : Application(), MediaNetworkOwner {
        val metered = MutableStateFlow(true)
        override val mediaNetworkMetered get() = metered.value
        override val mediaNetworkMeteredChanges: Flow<Boolean> get() = metered
    }

    private val network = ApplicationProvider.getApplicationContext<NetworkApplication>().metered
    private var playing by mutableStateOf(false)
    private var location: String? = null
    private val video = ImageRef(
        url = BEST,
        localPath = null,
        mime = "video/mp4",
        videoVariants = listOf(VideoVariant(BEST, height = 1080), VideoVariant(SMALL, height = 360)),
    )

    @Test
    fun `an adjacent page follows the network and the playing page keeps its rendition (ADR 0322)`() {
        show()
        assertEquals(SMALL, location)

        set(metered = false)
        assertEquals("a page composed on a metered network must take the larger rendition once Wi-Fi returns", BEST, location)

        set(metered = false, play = true)
        set(metered = true, play = true)
        assertEquals("a network change must not switch the playing video", BEST, location)

        set(metered = true, play = false)
        assertEquals(SMALL, location)
    }

    @Test
    fun `any order of network changes and swipes plays the rendition of the network last seen off screen (ADR 0322)`() {
        show()
        val random = Random(SEED)
        var expected = SMALL
        repeat(RANDOM_MOVES) { move ->
            val metered = random.nextBoolean()
            val play = random.nextBoolean()
            set(metered, play)
            if (!play) expected = if (metered) SMALL else BEST
            assertEquals("seed $SEED move $move metered=$metered playing=$play", expected, location)
        }
    }

    private fun show() {
        compose.setContent {
            val metered by rememberMediaNetworkMetered()
            location = rememberViewerPlayback(video, SourceKey.GELBOORU, VideoQuality.AUTO, null, null, metered, playing)?.location
        }
        compose.waitForIdle()
    }

    private fun set(metered: Boolean, play: Boolean = playing) {
        compose.runOnUiThread {
            network.value = metered
            playing = play
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
    }

    private companion object {
        const val BEST = "file:///missing/best.mp4"
        const val SMALL = "file:///missing/small.mp4"
        const val SEED = 1071
        const val RANDOM_MOVES = 60
    }
}
