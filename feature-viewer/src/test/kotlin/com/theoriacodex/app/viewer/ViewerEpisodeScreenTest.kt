package com.theoriacodex.app.viewer

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.ui.PlayerView
import com.theoriacodex.app.media.MediaNetworkOwner
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.domain.model.ViewerPlaybackMode
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerEpisodeScreenTest.PlayerApplication::class)
class ViewerEpisodeScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    open class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    class MeteredPlayerApplication : PlayerApplication(), MediaNetworkOwner {
        val metered = MutableStateFlow(false)
        override val mediaNetworkMetered get() = metered.value
        override val mediaNetworkMeteredChanges: Flow<Boolean> get() = metered
    }

    @Test fun `an episode rolls on into the next in the same player, which buffered it, without pausing or seeking, and each keeps its own progress (ADR 0228)`() {
        val episodes = listOf(episode("one", seconds = 2), episode("two", seconds = 3))
        val owner = testViewerOwner()
        val progress = mutableListOf<Pair<String, ViewerPlaybackProgress>>()
        val first = PlayerHistory(idleViewerPlayer())
        owner.replaceSession(session("watching", episodes).copy(series = ViewerSeries.Watching()))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme {
                ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction, onPlaybackProgress = { post, at, _ -> progress += post.id.sourcePostId to at }))
            }
        }

        compose.waitUntilSettled(10_000) {
            owner.state.value.currentPageIndex == 1 && "two.wav" in first.played &&
                player()?.currentMediaItem?.localConfiguration?.uri.toString().endsWith("two.wav")
        }

        assertEquals(listOf("one.wav", "two.wav"), first.played.distinct())
        assertEquals(2, first.mostItems)
        assertFalse("the next page started the player over instead of taking it on", first.startedOver)
        assertEquals(emptyList<String>(), first.stops - "paused at the end of two.wav")
        assertSame(first.player, player())
        assertEquals(1, first.player.mediaItemCount)
        assertTrue(first.player.currentMediaItem?.localConfiguration?.uri.toString().endsWith("two.wav"))
        assertTrue(progress.toString(), ("one" to ViewerPlaybackProgress(2_000, 2_000)) in progress)
        assertTrue(progress.toString(), progress.filter { it.first == "one" }.all { it.second.durationMs == 2_000L })
    }

    @Test fun `an episode with a chosen subtitle and audio language rolls on into the next with them, without pausing or seeking (ADR 0228, 0343)`() {
        val episodes = listOf(dubbed("one", seconds = 2), dubbed("two", seconds = 3))
        val owner = testViewerOwner()
        val first = PlayerHistory(idleViewerPlayer())
        owner.replaceSession(session("dubbed", episodes).copy(series = ViewerSeries.Watching()))
        owner.onAction(ViewerAction.ChooseSubtitle(PlaybackTrackChoice.Subtitle.Labelled("Signs")))
        owner.onAction(ViewerAction.ChooseAudio("English"))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }

        compose.waitUntilSettled(10_000) {
            owner.state.value.currentPageIndex == 1 && "two.wav" in first.played &&
                player()?.currentMediaItem?.localConfiguration?.uri.toString().endsWith("two.wav")
        }

        assertEquals(emptyList<String>(), first.stops - "paused at the end of two.wav")
        assertSame(first.player, player())
        val tracks = first.player.playbackTracks()
        assertEquals("Signs", tracks.subtitles.single { it.selected }.label)
        assertEquals("English", tracks.audio.single { it.selected }.label)
    }

    @Test fun `an episode picked by hand starts on the chosen subtitle and audio language, never on others first (ADR 0343)`() {
        val owner = testViewerOwner()
        val started = mutableListOf<String>()
        idleViewerPlayer().run {
            addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) {
                    val shown = playbackTracks()
                    if (shown.audio.isEmpty()) return
                    started += "${currentMediaItem?.localConfiguration?.uri?.lastPathSegment} ${shown.audio.filter { it.selected }.map { it.label }} ${shown.subtitles.filter { it.selected }.map { it.label }}"
                }
            })
        }
        owner.replaceSession(session("picked", listOf(dubbed("one", seconds = 20), dubbed("two", seconds = 20))).copy(series = ViewerSeries.Watching()))
        owner.onAction(ViewerAction.ChooseSubtitle(PlaybackTrackChoice.Subtitle.Labelled("Signs")))
        owner.onAction(ViewerAction.ChooseAudio("English"))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        compose.waitUntilSettled(10_000) { (player()?.currentPosition ?: 0L) >= 500L }

        owner.onAction(ViewerAction.SelectPage(1))
        compose.waitUntilSettled(10_000) { started.any { it.startsWith("two") } && (player()?.currentPosition ?: 0L) >= 500L }

        assertEquals(listOf("one.wav [English] [Signs]", "two.wav [English] [Signs]"), started.distinct())
    }

    @Config(application = MeteredPlayerApplication::class)
    @Test fun `a switch to a metered network while an episode plays still hands the next one over in the same player (ADR 0228)`() {
        val episodes = listOf(episode("one", seconds = 3), episode("two", seconds = 2))
        val owner = testViewerOwner()
        val first = PlayerHistory(idleViewerPlayer())
        owner.replaceSession(session("roaming", episodes).copy(series = ViewerSeries.Watching()))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        compose.waitUntilSettled(10_000) { "one.wav" in first.played && first.mostItems == 2 }

        compose.runOnUiThread { (compose.activity.application as MeteredPlayerApplication).metered.value = true }
        compose.waitUntilSettled(10_000) {
            owner.state.value.currentPageIndex == 1 && player()?.currentMediaItem?.localConfiguration?.uri.toString().endsWith("two.wav")
        }

        assertEquals(listOf("one.wav", "two.wav"), first.played.distinct())
        assertFalse("the next page started the player over instead of taking it on", first.startedOver)
        assertSame(first.player, player())
    }

    @Test fun `an episode set to play once stops at its end and never plays the next (ADR 0228)`() {
        val owner = testViewerOwner()
        val first = PlayerHistory(idleViewerPlayer())
        owner.replaceSession(session("once", listOf(episode("one", seconds = 2), episode("two", seconds = 3))).copy(series = ViewerSeries.Watching()))
        owner.onAction(ViewerAction.SetPlaybackMode(ViewerPlaybackMode.ONCE))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }

        compose.waitUntilSettled(10_000) { owner.state.value.controls.playback.completed }
        assertEquals(0, owner.state.value.currentPageIndex)
        assertEquals(listOf("one.wav"), first.played.distinct())
    }

    @Test fun `an episode that is not ready when the one before it ends still gets its page, which spins (ADR 0228)`() {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { silentServer ->
            val silent = listOf(MediaStream("http://127.0.0.1:${silentServer.localPort}/two.wav", "Server A"))
            val episodes = listOf(episode("one", seconds = 2), post("two", SourceKey.HITOMI, listOf(ImageRef(url = null, localPath = null, mime = null, streams = silent))))
            val owner = testViewerOwner()
            owner.replaceSession(session("silent", episodes).copy(series = ViewerSeries.Watching()))
            compose.setContent {
                val uiState by owner.state.collectAsState()
                MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
            }

            compose.waitUntilSettled(10_000) { owner.state.value.currentPageIndex == 1 }

            compose.waitForIdle()
            assertTrue(compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).isDisplayed())
        }
    }

    @Test fun `a server that joins while an episode plays never rebuilds its player (ADR 0228)`() {
        val episode = post("episode", SourceKey.HITOMI, emptyList())
        val snapshots = Channel<List<String>>(Channel.UNLIMITED)
        val resolver = object : ViewerPostResolver {

            override fun resolve(session: ViewerSessionIdentity, postId: PostId): Flow<Post?> = snapshots.receiveAsFlow().map { labels ->
                episode.copy(media = listOf(ImageRef(url = null, localPath = null, mime = null, streams = labels.map { MediaStream(wav(it, seconds = 4).absolutePath, it) })))
            }
        }
        val owner = testViewerOwner(postResolver = resolver)
        snapshots.trySend(listOf("B"))
        owner.replaceSession(session("late", listOf(episode)).copy(series = ViewerSeries.Watching()))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        compose.waitUntilSettled(10_000) { (player()?.currentPosition ?: 0L) >= 500L }
        val playing = requireNotNull(player())
        val states = mutableListOf<Int>()
        playing.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                states += playbackState
            }
        })

        snapshots.trySend(listOf("A", "B"))
        compose.waitUntilSettled(5_000) { owner.state.value.currentPage?.media?.single()?.ref?.streams?.size == 2 }
        compose.waitForIdle()

        assertSame(playing, player())
        assertTrue(states.toString(), Player.STATE_IDLE !in states)
        assertTrue(playing.currentMediaItem?.localConfiguration?.uri.toString().endsWith("B.wav"))
        snapshots.close()
    }

    @Test fun `a next episode watched partway is not buffered from its start, and opens where it was left (ADR 0228)`() {
        val episodes = listOf(episode("one", seconds = 2), episode("two", seconds = 10))
        val owner = testViewerOwner()
        val first = PlayerHistory(idleViewerPlayer())
        owner.replaceSession(session("resumed", episodes).copy(series = ViewerSeries.Watching(startPositionsMs = mapOf(episodes[1].id to 2_000L))))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        compose.waitUntilSettled(10_000) {
            owner.state.value.currentPageIndex == 1 && player()?.currentMediaItem?.localConfiguration?.uri.toString().endsWith("two.wav")
        }

        assertEquals("one.wav", first.played.firstOrNull())
        assertEquals(1, first.mostItems)
        assertTrue(requireNotNull(player()).currentPosition >= 2_000L)
    }

    private fun idleViewerPlayer(): Player {
        val pool = (compose.activity.application as PlayerApplication).videoPlaybackInfrastructure.viewerVideoPlayerPool
        val lease = pool.acquire(VideoPlaybackRequest(wav("idle", seconds = 1).absolutePath, emptyMap()))
        pool.recycle(lease)
        return lease.player
    }

    private class PlayerHistory(val player: Player) : Player.Listener {
        var mostItems = player.mediaItemCount
        val played = mutableListOf<String>()
        var startedOver = false
        val stops = mutableListOf<String>()

        init {
            player.addListener(this)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            mostItems = maxOf(mostItems, timeline.windowCount)
            if (timeline.isEmpty && played.isNotEmpty()) startedOver = true
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE && played.isNotEmpty()) startedOver = true
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) played += player.currentMediaItem?.localConfiguration?.uri?.lastPathSegment.orEmpty()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (player.isPlaying) played += mediaItem?.localConfiguration?.uri?.lastPathSegment.orEmpty()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && played.isNotEmpty()) {
                stops += if (player.playbackState == Player.STATE_ENDED) "paused at the end of ${player.currentMediaItem?.localConfiguration?.uri?.lastPathSegment}" else "paused, reason $reason"
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK && played.isNotEmpty()) stops += "seek"
        }
    }

    private fun player(): Player? = compose.activity.window.decorView.playerViews().firstOrNull { it.player?.isPlaying == true }?.player
        ?: compose.activity.window.decorView.playerViews().firstNotNullOfOrNull { it.player }

    private fun View.playerViews(): List<PlayerView> = when (this) {
        is PlayerView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).playerViews() }
        else -> emptyList()
    }

    private fun episode(name: String, seconds: Int): Post =
        post(name, SourceKey.HITOMI, listOf(ImageRef(url = null, localPath = null, mime = null, streams = listOf(MediaStream(wav(name, seconds).absolutePath, "Server A")))))

    private fun dubbed(name: String, seconds: Int): Post {
        val subtitles = File(compose.activity.cacheDir, "$name.vtt").apply { writeText("WEBVTT\n\n00:00.000 --> 00:05.000\n$name\n") }.absolutePath
        val stream = MediaStream(
            wav(name, seconds).absolutePath,
            "Server A",
            subtitles = listOf(MediaTrack(subtitles, "English"), MediaTrack(subtitles, "Signs")),
            audioTracks = listOf(MediaTrack(wav("$name-ja", seconds).absolutePath, "Japanese"), MediaTrack(wav("$name-en", seconds).absolutePath, "English")),
        )
        return post(name, SourceKey.HITOMI, listOf(ImageRef(url = null, localPath = null, mime = null, streams = listOf(stream))))
    }

    private fun wav(name: String, seconds: Int) = File(compose.activity.cacheDir, "$name.wav").apply { writeBytes(silence(seconds)) }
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
