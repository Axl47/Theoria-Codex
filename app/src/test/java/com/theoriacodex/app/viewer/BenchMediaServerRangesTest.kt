package com.theoriacodex.app.viewer

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BenchMediaServerRangesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `bench responses carry a strong validator, so a current page's spool download uses parallel ranges as on real hosts`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        File(folder.root, NAME).writeBytes(ByteArray(SIZE).also { "GIF89a".toByteArray().copyInto(it) })
        BenchMediaServer(folder.root, bytesPerSecond = BYTES_PER_SECOND, ttfbMs = 0L).use { server ->
            val url = "${server.baseUrl}/$NAME"
            val tag = (URI(url).toURL().openConnection() as HttpURLConnection).run {
                requestMethod = "HEAD"
                try { getHeaderField("ETag") } finally { disconnect() }
            }
            assertTrue("ETag was $tag", tag != null && tag.startsWith("\""))
            server.reset()
            assertEquals(SIZE.toLong(), warmRemoteViewerGif(context, SourceKey.PIXIV, url, MutableStateFlow(AdmissionRole.ACTIVE)))
            val requests = server.snapshot().getJSONObject("/$NAME").getInt("requests")
            assertTrue("requests were $requests", requests > 1)
        }
    }

    private companion object {
        const val NAME = "ranged.gif"
        const val SIZE = 4 * 1024 * 1024
        const val BYTES_PER_SECOND = 8L * 1024 * 1024
    }
}
