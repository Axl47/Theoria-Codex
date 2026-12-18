@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.media3.datasource.DataSpec
import com.theoriacodex.app.network.withCancellableCalls
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CancellableReadsTest {
    private val server = StreamFixtureServer(mapOf("/stalled.mov" to FixtureRoute.Stall), keepAlive = true)
    private val infrastructure = VideoPlaybackInfrastructure(RuntimeEnvironment.getApplication(), OkHttpClient())
    private val stalled = "${server.base}/stalled.mov"

    @After fun stopServer() = server.close()

    @Test fun `cancelling a frame sample abandons its read at once, even while the server stalls (ADR 0346)`() = assertAbandonedAtOnce {
        infrastructure.sampleFrames(stalled, STREAM_FIXTURE_HEADERS, count = 3, sizePx = 64, NetworkBudget(1L shl 20))
    }

    @Test fun `cancelling a read with cancellable calls abandons it at once, even while the server stalls (ADR 0346)`() = assertAbandonedAtOnce {
        withCancellableCalls { calls ->
            infrastructure.dataSourceFactory(STREAM_FIXTURE_HEADERS, calls).createDataSource().open(DataSpec(Uri.parse(stalled)))
        }
    }

    private fun assertAbandonedAtOnce(read: suspend () -> Unit) {
        val job = CoroutineScope(Dispatchers.IO).launch { read() }
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (server.ranges.isEmpty()) {
            check(System.nanoTime() < deadline) { "The read never reached the server" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }

        val started = System.nanoTime()
        runBlocking { job.cancelAndJoin() }

        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(3))
    }
}
