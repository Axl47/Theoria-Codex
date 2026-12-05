package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
class PixivUgoiraDiscardTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val twoFrames = framesJson("0001.png", "0002.png")
    private val zip = frameZip("0001.png", "0002.png")
    private val firstEnd = firstFrameEnd(zip).toInt()
    private val damaged = zip.copyOf().also { it[firstEnd - 1] = (it[firstEnd - 1] + 1).toByte() }

    @Test
    fun `an export over its decode budget keeps the archive, which then plays from disk with the host unavailable (ADR 0239)`() = spoolTest {
        listOf(false, true).forEach { cachedFirst ->
            val host = ScriptedMediaHost(zip)
            val directory = temporaryFolder.newFolder()
            val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host, decode = { source, frames, size, publish ->
                val budget = if (size == UgoiraSizeBucket.EXPORT) 1L else ugoiraPlaybackBudget(size)
                decodeUgoiraFrames(source, frames, size, publish, budget)
            })
            if (cachedFirst) assertTrue(client.load("export", UgoiraSizeBucket.CARD).isSuccess)

            val failure = client.load("export", UgoiraSizeBucket.EXPORT).exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals("Pixiv ugoira decoded frames exceed memory limit", failure?.message)

            host.status = HTTP_UNAVAILABLE
            client.releaseMemoryCaches()
            assertEquals(2, client.load("export", UgoiraSizeBucket.CARD).getOrThrow().frames.size)
            assertEquals("cached first: $cachedFirst", 1, host.requests.size)
        }
    }

    @Test
    fun `a cached archive whose listed frame fails its checksum is downloaded again within the same load (ADR 0239)`() = spoolTest {
        val host = ScriptedMediaHost(zip)
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host)
        assertTrue(client.load("flipped", UgoiraSizeBucket.CARD).isSuccess)
        directory.spoolFiles().single().writeBytes(damaged)
        client.releaseMemoryCaches()

        val reloaded = client.load("flipped", UgoiraSizeBucket.CARD)

        assertEquals(2, reloaded.getOrThrow().frames.size)
        assertEquals(2, host.wholeRequests)
        assertTrue(zip.contentEquals(directory.spoolFiles().single().readBytes()))
    }

    @Test
    fun `a cached archive that fails its structure check is downloaded again within the same load (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png"))
        assertTrue(temporaryFolder.fixtureClient(directory, host = host).warmArchive("damaged-cache"))
        val cached = directory.spoolFiles().single()
        cached.writeBytes(cached.readBytes().also { bytes -> bytes.fill(0, bytes.size - END_OF_CENTRAL_DIRECTORY_BYTES) })

        val fresh = temporaryFolder.fixtureClient(directory, host = host)

        assertTrue(fresh.load("damaged-cache", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(2, host.wholeRequests)
    }

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private companion object {
        const val HTTP_UNAVAILABLE = 503
        const val TIMEOUT_MS = 25_000L
    }
}
