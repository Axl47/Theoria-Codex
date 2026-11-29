package com.theoriacodex.app.viewer

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerEpisodeRollOnTest.PlayerApplication::class)
class ViewerEpisodeRollOnTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    @Test fun `an episode rolls on into the next in the same player, which buffered it, and each keeps its own progress (ADR 0228)`() {
        val episodes = listOf(episode("one", seconds = 2), episode("two", seconds = 3))
        val owner = testViewerOwner()
        val progress = mutableListOf<Pair<String, ViewerPlaybackProgress>>()
        owner.replaceSession(session("watching", episodes).copy(series = ViewerSeries.Watching()))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme {
                ViewerScreen(uiState = uiState, host = ViewerScreenHost(onAction = owner::onAction, onPlaybackProgress = { post, at -> progress += post.id.sourcePostId to at }))
            }
        }

        compose.waitUntilSettled(10_000) { player()?.isPlaying == true }
        val first = requireNotNull(player())
        compose.waitUntilSettled(5_000) { first.mediaItemCount == 2 }
        compose.waitUntilSettled(10_000) { owner.state.value.currentPageIndex == 1 && player()?.isPlaying == true }

        assertSame(first, player())
        assertEquals(1, first.mediaItemCount)
        assertTrue(first.currentMediaItem?.localConfiguration?.uri.toString().endsWith("two.wav"))
        assertTrue(progress.toString(), ("one" to ViewerPlaybackProgress(2_000, 2_000)) in progress)
        assertTrue(progress.toString(), progress.filter { it.first == "one" }.all { it.second.durationMs == 2_000L })
    }

    private fun player(): Player? = compose.activity.window.decorView.playerViews().firstOrNull { it.player?.isPlaying == true }?.player
        ?: compose.activity.window.decorView.playerViews().firstNotNullOfOrNull { it.player }

    private fun View.playerViews(): List<PlayerView> = when (this) {
        is PlayerView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).playerViews() }
        else -> emptyList()
    }

    private fun episode(name: String, seconds: Int): Post {
        val file = File(compose.activity.cacheDir, "$name.wav").apply { writeBytes(silence(seconds)) }
        return post(name, SourceKey.HITOMI, listOf(ImageRef(url = null, localPath = null, mime = null, streams = listOf(MediaStream(file.absolutePath, "Server A")))))
    }
}

private fun silence(seconds: Int, sampleRate: Int = 8_000): ByteArray {
    val dataBytes = seconds * sampleRate * 2
    return ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        putShort(2).putShort(16)
        put("data".toByteArray()).putInt(dataBytes)
    }.array()
}
