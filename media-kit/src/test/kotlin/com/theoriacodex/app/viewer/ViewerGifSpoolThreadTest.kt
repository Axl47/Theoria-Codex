package com.theoriacodex.app.viewer

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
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
}
