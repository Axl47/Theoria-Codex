package com.theoriacodex.app.viewer

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.net.InetSocketAddress
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerGifSpoolThreadTest {
    @Test
    fun `marking current Viewer GIFs resolves the spool directory off the calling thread`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val readers = Collections.synchronizedList(mutableListOf<Thread>())
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = app
            override fun getCacheDir(): File = super.getCacheDir().also { readers += Thread.currentThread() }
        }
        val caller = Thread.currentThread()

        markCurrentViewerGifs(context, SourceKey.PIXIV, listOf("https://i.pximg.net/a.gif"))

        assertTrue(readers.isNotEmpty())
        assertFalse(caller in readers)
    }

    @Test
    fun `a warmed Viewer GIF reads its finished file off the calling thread`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val bytes = "GIF89a warm fixture".toByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/warm.gif") { exchange ->
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val caller = Thread.currentThread()
        try {
            val url = "http://127.0.0.1:${server.address.port}/warm.gif"
            val reader = readRemoteViewerGif(context, SourceKey.PIXIV, url, MutableStateFlow(AdmissionRole.NEXT_SWIPE), hold = {}) { Thread.currentThread() }

            assertNotEquals(caller, reader)
        } finally { server.stop(0) }
    }
}
