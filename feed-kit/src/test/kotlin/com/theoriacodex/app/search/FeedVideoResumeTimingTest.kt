@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.search

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.time.Duration
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(application = FeedCardActivationTest.PlayerApplication::class)
class FeedVideoResumeTimingTest {
    @get:Rule val compose = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<FeedCardActivationTest.PlayerApplication>()
    private val pool get() = application.videoPlaybackInfrastructure.feedPreviewPlayerPool
    private val active = mutableStateOf(true)
    private lateinit var rootView: View

    @Test
    fun `a card resuming a stopped player times the start from the resume (ADR 0262)`() {
        val clip = File(application.cacheDir, "resume.mov").apply {
            writeBytes(application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() })
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            rootView = LocalView.current
            SearchVideoPreview(
                media = ImageRef(url = null, localPath = clip.absolutePath, mime = "video/mp4"),
                postId = PostId(SourceKey.GELBOORU, "resume"),
                mediaIndex = 0,
                sourceKey = SourceKey.GELBOORU,
                playbackDiagnosticsEnabled = false,
                isActive = active.value,
                keepLeaseWhileInactive = true,
                modifier = Modifier.size(80.dp),
            )
        }
        awaitReady()
        compose.runOnUiThread { pool.stopForViewer() }
        setActive(false)
        compose.mainClock.advanceTimeBy(FRAME_MS)
        val seen = MediaTimings.log.snapshot().toSet()

        setActive(true)
        compose.mainClock.advanceTimeByFrame()
        ShadowSystemClock.advanceBy(Duration.ofMillis(RESUME_WAIT_MS))
        awaitReady()
        compose.runOnUiThread { pool.stopForViewer() }

        val event = MediaTimings.log.snapshot().single { it !in seen }.event
        assertTrue("$event", checkNotNull(event.loadedMs) >= RESUME_WAIT_MS)
    }

    private fun setActive(value: Boolean) = compose.runOnUiThread {
        active.value = value
        Snapshot.sendApplyNotifications()
    }

    private fun awaitReady() {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (player()?.playbackState != Player.STATE_READY) {
            check(System.nanoTime() < deadline) { "Timed out waiting for a ready player: ${player()?.playerError}" }
            compose.mainClock.advanceTimeBy(FRAME_MS)
            player()?.let { shadowOf(it.playbackLooper).idleFor(Duration.ofMillis(FRAME_MS)) }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2L)
        }
    }

    private fun player(): ExoPlayer? = playerViews(rootView).firstNotNullOfOrNull { it.player as? ExoPlayer }

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }

    private companion object {
        const val FRAME_MS = 16L
        const val RESUME_WAIT_MS = 4_000L
    }
}
