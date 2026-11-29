package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.viewer.state.ViewerEpisodeChoice
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerStreamPrefetchTest.PlayerApplication::class)
class ViewerStreamPrefetchTest {
    class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    private class RangeServer {
        val ranges = LinkedBlockingQueue<String>()
        val socket = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also { socket ->
            thread(isDaemon = true) {
                runCatching {
                    socket.accept().use { client ->
                        val headers = client.getInputStream().bufferedReader().lineSequence().takeWhile(String::isNotEmpty).toList()
                        ranges += headers.firstOrNull { it.startsWith("range:", ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
                        client.getOutputStream().write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-0/1\r\nContent-Length: 1\r\n\r\nx".toByteArray())
                    }
                }
            }
        }
    }

    private val server = RangeServer()
    private val otherServer = RangeServer()
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before fun connectWifi() {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    @After fun stopServers() {
        server.socket.close()
        otherServer.socket.close()
    }

    private fun episode(streams: List<MediaStream>, id: String = "/e/1") = ViewerMediaState(
        key = ViewerMediaKey(PostId(SourceKey.parseOrThrow("custom_aniyomi_1"), id), 0),
        ref = ImageRef(streams.first().url, null, null, streams = streams),
        kind = ViewerMediaKind.VIDEO,
        displayLocation = streams.first().url,
    )

    @Test
    fun `an episode, which plays outside the shared video cache, is never warmed into it, only its connection is (ADR 0229)`() = runTest {
        val result = prefetchViewerMedia(application, episode(listOf(MediaStream("http://127.0.0.1:${server.socket.localPort}/episode.mp4", "1080p"))), VideoQuality.AUTO)

        assertEquals(ViewerPrefetchOutcome.SKIPPED, result.outcome)
        assertEquals("bytes=0-0", server.ranges.poll(10, TimeUnit.SECONDS))
    }

    @Test
    fun `the next episode's warm-up goes to the server the session picked, which the player will also use, not the first one (ADR 0229)`() = runTest {
        val first = MediaStream("http://127.0.0.1:${server.socket.localPort}/episode.mp4", "A")
        val picked = MediaStream("http://localhost:${otherServer.socket.localPort}/episode.mp4", "B")
        val playing = episode(listOf(first, picked), id = "/e/0")
        val next = episode(listOf(first, picked))
        val pages = listOf(playing, next).map { media -> ViewerPageState(ViewerOwnerTestData.post(media.key.postId.sourcePostId), listOf(media)) }
        val choice = ViewerEpisodeChoice(streamLabel = "B")

        val request = viewerPrefetchAction(pages, playing.key, swipeTarget = null, episode = choice).requests.single { it.key == next.key }
        prefetchViewerMedia(application, next, VideoQuality.AUTO, streamLabel = request.streamLabel)

        assertEquals(picked.url, next.ref.viewerPlayback(next.key.postId.source, VideoQuality.AUTO, false, streamLabel = choice.streamLabelFor(next.key))?.location)
        assertEquals("bytes=0-0", otherServer.ranges.poll(10, TimeUnit.SECONDS))
        assertNull(server.ranges.poll(1, TimeUnit.SECONDS))
    }
}
