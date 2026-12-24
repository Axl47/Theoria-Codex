@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.theoriacodex.app.media.MediaHttpException
import com.theoriacodex.app.media.UndecodableImageException
import com.theoriacodex.app.media.spool.SpoolFailure
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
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
        assertNull(UndecodableImageException("damaged").feedCardRetryDelayMs(0))
        assertNull(UgoiraArchiveDamaged().feedCardRetryDelayMs(0))
        assertNotNull(SourceAdapterException(SourceFailureReason.NETWORK).feedCardRetryDelayMs(0))
        assertNull(SourceAdapterException(SourceFailureReason.AUTH_REQUIRED).feedCardRetryDelayMs(0))
    }

    @Test fun `each failure in a row waits longer, and longest at a rate limit that names no time (ADR 0301)`() {
        val reset = player(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L), (0..7).map { reset.feedCardRetryDelayMs(it) })
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 60_000L), (0..3).map { refused(429).feedCardRetryDelayMs(it) })
        assertEquals(1_000L, refused(429, "1").feedCardRetryDelayMs(0))
        assertEquals(40_000L, refused(429, "40").feedCardRetryDelayMs(0))
        assertEquals(4_000L, refused(503, "1").feedCardRetryDelayMs(2))
        val wait = mapOf("Retry-After" to listOf("300"))
        assertEquals(listOf(300_000L, 300_000L), listOf(SpoolFailure.Http(429, wait), MediaHttpException(503, wait)).map { it.feedCardRetryDelayMs(0) })
        assertEquals("one retry asks for every candidate", 40_000L, listOf(reset, refused(404), refused(429, "40")).feedCardRetryDelayMs(0))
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
