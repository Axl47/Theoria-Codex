package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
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

    private val ranges = LinkedBlockingQueue<String>()
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also { socket ->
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

    @After fun stopServer() = server.close()

    @Test
    fun `an episode, which plays outside the shared video cache, is never warmed into it, only its connection is (ADR 0229)`() = runTest {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
        val stream = MediaStream("http://127.0.0.1:${server.localPort}/episode.mp4", "1080p")
        val episode = ViewerMediaState(
            key = ViewerMediaKey(PostId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/e/1"), 0),
            ref = ImageRef(stream.url, null, null, streams = listOf(stream)),
            kind = ViewerMediaKind.VIDEO,
            displayLocation = stream.url,
        )

        val result = prefetchViewerMedia(application, episode, VideoQuality.AUTO)

        assertEquals(ViewerPrefetchOutcome.SKIPPED, result.outcome)
        assertEquals("bytes=0-0", ranges.poll(10, TimeUnit.SECONDS))
    }
}
