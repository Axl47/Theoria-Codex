@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.theoriacodex.domain.model.MediaTrack
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = VideoTransfersTest.Host::class)
class VideoReaderIsolationTest {
    private val bytes = ByteArray(65536) { (it * 13).toByte() }
    private val release = CountDownLatch(1)
    private val sent = CountDownLatch(1)
    private val server = StreamFixtureServer(
        mapOf(
            "/video.mp4" to FixtureRoute.GatedTail(bytes, 8192, sent, release),
            "/audio.wav" to FixtureRoute.Body(bytes),
        ),
    )
    private val video = VideoPlaybackInfrastructure(RuntimeEnvironment.getApplication())
    private val grid = video.feedWindow().apply { show() }
    private val audio = MediaTrack("${server.base}/audio.wav", "English")
    private val clip = VideoPlaybackRequest("${server.base}/video.mp4", STREAM_FIXTURE_HEADERS, audioTracks = listOf(audio))
    private val factory = video.playbackDataSourceFactory(clip, boundedLocks = true)
    private val first = factory.createDataSource()
    private val second = factory.createDataSource()
    private val spec = DataSpec.Builder().setUri(clip.location).setKey(clip.transferKey).setLength(bytes.size.toLong()).build()

    @After fun close() {
        release.countDown()
        first.close()
        second.close()
        grid.hide()
        server.close()
    }

    @Test fun `an audio track opening first leaves the pending video head available`() = runBlocking {
        grid.visible(listOf(clip))
        assertTrue(sent.await(2, TimeUnit.SECONDS))
        openAudio()
        second.open(spec)
        assertTrue(video.isEarlyHeadAdopted(clip))
        release.countDown()
        assertArrayEquals(bytes, second.readBytes(bytes.size))
        assertEquals(1, server.paths().count { it == "/video.mp4" })
    }

    @Test fun `an open audio track does not exclude a video drain`() = runBlocking {
        openAudio()
        pause(second)
        release.countDown()
        assertArrayEquals(bytes.copyOfRange(8192, bytes.size), second.readBytes(bytes.size - 8192))
    }

    @Test fun `another reader cannot cancel a borrowed response`() = runBlocking {
        pause(first)
        second.open(spec)
        release.countDown()
        assertArrayEquals(bytes.copyOfRange(8192, bytes.size), first.readBytes(bytes.size - 8192))
        assertArrayEquals(bytes, second.readBytes(bytes.size))
        assertEquals(2, server.paths().size)
    }

    @Test fun `a second reader can lend its socket while the first plays an adopted head`() = runBlocking {
        grid.visible(listOf(clip))
        assertTrue(sent.await(2, TimeUnit.SECONDS))
        first.open(spec)
        assertTrue(video.isEarlyHeadAdopted(clip))
        pause(second)
        release.countDown()
        assertArrayEquals(bytes, first.readBytes(bytes.size))
        assertArrayEquals(bytes.copyOfRange(8192, bytes.size), second.readBytes(bytes.size - 8192))
    }

    private fun openAudio() {
        first.open(DataSpec.Builder().setUri(audio.url).setLength(1).build())
        first.readBytes(1)
    }

    private suspend fun pause(source: DataSource) {
        source.open(spec)
        assertArrayEquals(bytes.copyOf(8192), source.readBytes(8192))
        withTimeout(2_000) { while (video.activeIdleDrainCount() == 0) delay(1) }
    }

    private fun DataSource.readBytes(size: Int) = ByteArray(size).also { buffer ->
        var offset = 0
        while (offset < size) {
            val count = read(buffer, offset, size - offset)
            check(count > 0)
            offset += count
        }
    }
}
