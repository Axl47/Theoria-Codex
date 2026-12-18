package com.theoriacodex.app.viewer

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.domain.model.SourceKey
import java.io.RandomAccessFile
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [RefusingMovie::class])
class ViewerLocalGifLimitsTest {
    @get:Rule val temporary = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    @After
    fun releaseMovie() = RefusingMovie.reset()

    @Test
    fun `local GIFs past the size or canvas ceiling are rejected before Movie sees them, and a valid one plays on the streaming decoder (ADR 0231, ADR 0336)`() {
        val valid = FixtureGif(4, 2, listOf(FixtureFrame(0, 0, 4, 2, ByteArray(8))), globalPalette = intArrayOf(0xFF0000, 0x0000FF)).encode()
        val oversized = temporary.newFile("oversized.gif").also { file -> RandomAccessFile(file, "rw").use { it.setLength(MAX_VIEWER_GIF_BYTES + 1) } }
        val hugeCanvas = temporary.newFile("canvas.gif").apply { writeBytes(valid.copyOf().also { bytes -> (6..9).forEach { bytes[it] = 0xFF.toByte() } }) }
        val playable = temporary.newFile("valid.gif").apply { writeBytes(valid) }
        val locations = listOf(oversized, hugeCanvas, playable).map { it.absolutePath }
        val rejected = Collections.synchronizedSet(mutableSetOf<String>())
        val shown = CopyOnWriteArrayList<StreamedViewerGif?>()

        runBlocking {
            val load = launch(Dispatchers.IO) {
                loadFirstGifMovie(context, SourceKey.PIXIV, locations, 1, flowOf(true), null, ViewerGifRecord(null), rejected) { shown += it }
            }
            withTimeout(TIMEOUT_MS) { while (shown.lastOrNull()?.timeline?.value?.complete != true) delay(POLL_MS) }
            assertTrue("a playing local GIF must keep its streamed player", load.isActive)
            load.cancelAndJoin()
        }

        val player = shown.filterNotNull().last()
        assertEquals(4, checkNotNull(player.timeline.value).width)
        assertEquals(locations.take(2).toSet(), rejected.toSet())
        assertTrue("Movie was offered a local GIF", RefusingMovie.offered.isEmpty())
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 10L
    }
}
