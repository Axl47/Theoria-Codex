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
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.viewer.VIDEO_DECODER_RETRY_DELAY_MS
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = FeedCardActivationTest.PlayerApplication::class)
class FeedVideoDecoderRetryTest {
    @get:Rule val compose = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<FeedCardActivationTest.PlayerApplication>()
    private val pool get() = application.videoPlaybackInfrastructure.feedPreviewPlayerPool
    private val active = mutableStateOf(true)
    private val errors = mutableListOf<Int>()
    private var fallbacks = 0
    private lateinit var rootView: View

    @Test
    fun `a card retries a decoder error once and falls back on the second (ADR 0301)`() {
        val player = showPlayingCard()
        val seen = MediaTimings.log.snapshot().toSet()

        player.fail(PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED)
        await { errors.size == 1 && player.isReady() }
        assertEquals(0, fallbacks)
        assertEquals("the retried start must not be recorded as failed", emptyList<Any>(), MediaTimings.log.snapshot().filterNot { it in seen })

        player.fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        await { fallbacks == 1 }
        assertEquals(2, errors.size)
    }

    @Test
    fun `a card falls back at once on an error a retry cannot fix (ADR 0301)`() {
        val player = showPlayingCard()
        player.fail(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        await { fallbacks == 1 }
        assertEquals(1, errors.size)
    }

    @Test
    fun `a different error while a retry waits falls back (ADR 0301)`() {
        val player = showPlayingCard()
        setActive(false)
        player.fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        await { errors.size == 1 }

        player.failSource(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        await { fallbacks == 1 }

        setActive(true)
        settle(2 * VIDEO_DECODER_RETRY_DELAY_MS)
        assertEquals("a card that fell back must not prepare again", Player.STATE_IDLE, player.playbackState)
    }

    @Test
    fun `a card that stops playing holds its retry until it plays again (ADR 0301)`() {
        val player = showPlayingCard()
        setActive(false)
        player.fail(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        await { errors.size == 1 }
        settle(FEED_PLAYER_RELEASE_GRACE_MS / 2)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertTrue(player.playerError != null)

        setActive(true)
        await { player.isReady() }
        assertEquals(0, fallbacks)
    }

    @Test
    fun `a retry dropped with its lease leaves the next lease its own (ADR 0301)`() {
        val player = showPlayingCard()
        setActive(false)
        player.fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        await { errors.size == 1 }
        settle(2 * FEED_PLAYER_RELEASE_GRACE_MS)
        assertEquals(0, pool.activePlayerCount())

        setActive(true)
        await { playerOrNull()?.isReady() == true }
        checkNotNull(playerOrNull()).fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        await { errors.size == 2 && playerOrNull()?.isReady() == true }
        assertEquals(0, fallbacks)
    }

    @Test
    fun `any order of errors, stops and releases gives each lease one retry (ADR 0301)`() {
        val player = showPlayingCard()
        val random = Random(SEED)
        var retried = false
        var fellBack = false
        var expectedFallbacks = 0
        var heldWhileHidden = 0
        var releasedMidRetry = 0
        var leased = true
        repeat(RANDOM_MOVES) { move ->
            val context = "seed $SEED move $move"
            when (random.nextInt(4)) {
                0 -> if (pool.activePlayerCount() == 1 && player.isReady()) {
                    val errorsBefore = errors.size
                    player.fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
                    await { errors.size > errorsBefore }
                    if (retried) {
                        expectedFallbacks += 1
                        fellBack = true
                        await { fallbacks == expectedFallbacks }
                    }
                    retried = true
                }
                1 -> setActive(false)
                2 -> {
                    setActive(true)
                    if (!fellBack) await { player.isReady() }
                }
                else -> settle(if (random.nextBoolean()) STEP_MS else 2 * FEED_PLAYER_RELEASE_GRACE_MS)
            }
            assertEquals(context, expectedFallbacks, fallbacks)
            val stillLeased = pool.activePlayerCount() == 1
            if (!active.value && player.playerError != null) {
                assertEquals(context, Player.STATE_IDLE, player.playbackState)
                if (stillLeased && !fellBack) heldWhileHidden += 1
            }
            if (leased && !stillLeased) {
                if (retried && !fellBack && player.playerError != null) releasedMidRetry += 1
                retried = false
                fellBack = false
            }
            leased = stillLeased
        }
        assertTrue(
            "the seed must reach every moment: held=$heldWhileHidden released=$releasedMidRetry fell=$expectedFallbacks",
            heldWhileHidden > 0 && releasedMidRetry > 0 && expectedFallbacks > 1,
        )
    }

    private fun showPlayingCard(): ExoPlayer {
        val clip = File(application.cacheDir, "decoder-retry.mov").apply {
            writeBytes(application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() })
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            rootView = LocalView.current
            SearchVideoPreview(
                media = ImageRef(url = null, localPath = clip.absolutePath, mime = "video/mp4"),
                postId = PostId(SourceKey.GELBOORU, "retry"),
                mediaIndex = 0,
                sourceKey = SourceKey.GELBOORU,
                playbackDiagnosticsEnabled = false,
                isActive = active.value,
                keepLeaseWhileInactive = true,
                modifier = Modifier.size(80.dp),
                onPlaybackError = { fallbacks += 1 },
            )
        }
        await { playerOrNull()?.isReady() == true }
        val player = checkNotNull(playerOrNull())
        player.addListener(object : Player.Listener {
            override fun onPlayerErrorChanged(error: PlaybackException?) {
                if (error != null) errors += error.errorCode
            }
        })
        return player
    }

    private fun setActive(value: Boolean) {
        compose.runOnUiThread {
            active.value = value
            Snapshot.sendApplyNotifications()
        }
        settle(STEP_MS)
    }

    private fun ExoPlayer.isReady() = playbackState == Player.STATE_READY && playerError == null

    private fun ExoPlayer.fail(errorCode: Int) = failWith {
        ExoPlaybackException.createForRenderer(
            IOException("injected"), "injected", 0, null, C.FORMAT_HANDLED, null, false, errorCode,
        )
    }

    private fun ExoPlayer.failSource(errorCode: Int) = failWith { ExoPlaybackException.createForSource(IOException("injected"), errorCode) }

    private fun ExoPlayer.failWith(error: () -> ExoPlaybackException) {
        createMessage { _, _ -> throw error() }.send()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            val player = playerOrNull()
            check(System.nanoTime() < deadline) {
                "Timed out: state=${player?.playbackState} error=${player?.playerError} errors=$errors fallbacks=$fallbacks"
            }
            settle(STEP_MS)
        }
    }

    private fun settle(ms: Long) {
        var left = ms
        do {
            compose.runOnUiThread { Snapshot.sendApplyNotifications() }
            compose.mainClock.advanceTimeBy(STEP_MS)
            playerOrNull()?.let { shadowOf(it.playbackLooper).idleFor(Duration.ofMillis(STEP_MS)) }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MS))
            Thread.sleep(2L)
            left -= STEP_MS
        } while (left > 0)
    }

    private fun playerOrNull(): ExoPlayer? =
        if (::rootView.isInitialized) playerViews(rootView).firstNotNullOfOrNull { it.player as? ExoPlayer } else null

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }

    private companion object {
        const val STEP_MS = 20L
        const val SEED = 888
        const val RANDOM_MOVES = 120
    }
}
