package com.theoriacodex.app

import android.app.Application
import android.content.ClipData
import android.content.Intent
import androidx.core.net.toUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class IncomingPayloadIntentTest {
    @Test
    fun `incoming payload uses data then stream then clip and clear removes every carrier`() {
        val dataUri = "https://example.test/incoming".toUri()
        val streamUri = "content://com.theoriacodex.test/stream.json".toUri()
        val clipUri = "content://com.theoriacodex.test/clip.json".toUri()
        val intent = Intent().apply {
            data = dataUri
            putExtra(Intent.EXTRA_STREAM, streamUri)
            clipData = ClipData.newRawUri("incoming", clipUri)
        }

        assertEquals(dataUri, intent.incomingPayloadUri())
        intent.data = null
        assertEquals(streamUri, intent.incomingPayloadUri())
        intent.removeExtra(Intent.EXTRA_STREAM)
        assertEquals(clipUri, intent.incomingPayloadUri())

        intent.data = dataUri
        intent.putExtra(Intent.EXTRA_STREAM, streamUri)
        intent.clearConsumedIncomingPayload()

        assertNull(intent.incomingPayloadUri())
        assertNull(intent.data)
        assertFalse(intent.hasExtra(Intent.EXTRA_STREAM))
        assertNull(intent.clipData)
    }
}
