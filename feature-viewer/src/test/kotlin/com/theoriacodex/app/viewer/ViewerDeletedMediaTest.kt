package com.theoriacodex.app.viewer

import android.app.Application
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerDeletedMediaTest {
    @Test fun `a plain video whose file is gone asks its source for a new address, and other failures do not`() {
        assertEquals(1, asksAfter(status(404)))
        assertEquals(0, asksAfter(status(403)))
        assertEquals(0, asksAfter(PlaybackException("offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
    }

    @Test fun `each dead address of a page is asked about once`() {
        val session = ViewerImageSession()
        val post = testPost(sourcePostId = "gone")
        val dead = ImageRef("https://example.test/old.mp4", null, "video/mp4")
        val asked = mutableListOf<String?>()
        val recover = { _: Post, failed: ImageRef -> asked += failed.url; Unit }

        session.recoverOnce(post, 0, dead, recover)
        session.recoverOnce(post, 0, dead, recover)
        session.recoverOnce(post, 0, dead.copy(url = "https://example.test/new.mp4"), recover)

        assertEquals(listOf("https://example.test/old.mp4", "https://example.test/new.mp4"), asked)
    }

    private fun asksAfter(error: PlaybackException): Int {
        var asks = 0
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        val state = ViewerVideoState(pending = null).apply { this.player = player }
        val recovery = ViewerVideoRecovery(ViewerMediaLoad(ViewerMediaKey(testPost().id, 0), 0L))
        val events = viewerRendererEvents(null, ViewerMediaKey(testPost().id, 0), 0L, {}, {}, {})
        val listener: Player.Listener = viewerVideoListener(player, state, recovery, { events }) { asks++ }
        listener.onPlayerError(error)
        player.release()
        return asks
    }

    private fun status(code: Int): PlaybackException {
        val request = DataSpec(Uri.parse("https://example.test/gone.mp4"))
        val cause = HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), request, ByteArray(0))
        return PlaybackException("status $code", cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }
}
