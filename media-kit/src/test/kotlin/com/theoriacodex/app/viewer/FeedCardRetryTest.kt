@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.theoriacodex.app.media.spool.SpoolFailure
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedCardRetryTest {
    @Test fun `only a failure that can pass is retried, whichever player or loader reports it (ADR 0301)`() {
        for (status in listOf(408, 429, 500, 503)) {
            assertNotNull("$status", refused(status).feedCardRetryDelayMs(0))
            assertNotNull("$status", SpoolFailure.Http(status).feedCardRetryDelayMs(0))
        }
        for (status in listOf(403, 404, 410)) {
            assertNull("$status", refused(status).feedCardRetryDelayMs(0))
            assertNull("$status", SpoolFailure.Http(status).feedCardRetryDelayMs(0))
        }
        assertNotNull(player(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED).feedCardRetryDelayMs(0))
        assertNotNull(player(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED).feedCardRetryDelayMs(0))
        assertNull(player(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED).feedCardRetryDelayMs(0))
        assertNull(player(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED).feedCardRetryDelayMs(0))
        assertNotNull(SpoolFailure.Transport(IOException("reset")).feedCardRetryDelayMs(0))
        assertNull(SpoolFailure.TooLarge(1L).feedCardRetryDelayMs(0))
        assertNull(MediaRefused("gone").feedCardRetryDelayMs(0))
        assertNull(IllegalStateException("not a picture").feedCardRetryDelayMs(0))
    }

    @Test fun `each failure in a row waits longer, up to fifteen seconds or the time the host asks for (ADR 0301)`() {
        val reset = player(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L), (0..5).map { reset.feedCardRetryDelayMs(it) })
        assertEquals(40_000L, refused(429, "40").feedCardRetryDelayMs(0))
        assertEquals(4_000L, refused(503, "1").feedCardRetryDelayMs(2))
    }

    private fun player(code: Int, cause: Throwable = IOException("injected")) = PlaybackException("injected", cause, code)

    private fun refused(status: Int, retryAfter: String? = null) = player(
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        HttpDataSource.InvalidResponseCodeException(
            status, null, null, retryAfter?.let { mapOf("Retry-After" to listOf(it)) }.orEmpty(),
            DataSpec(Uri.parse("https://example.test/a.mp4")), ByteArray(0),
        ),
    )
}
