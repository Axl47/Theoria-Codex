package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `a streamed frame that fails its checksum ends the running download, so the next load downloads the archive again from byte 0 (ADR 0239)`() = spoolTest {
        val host = ScriptedMediaHost(damaged).apply { holdWholeAfter = firstEnd.toLong() }
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host)

        val failure = client.observeLoad("damaged", UgoiraSizeBucket.CARD).first().exceptionOrNull()

        assertTrue("$failure", failure is UgoiraFrameDamaged)
        assertEquals("the damaged download left no file behind", emptyList<String>(), directory.spoolFiles().map { it.name })
        host.bytes = zip
        val next = async { client.load("damaged", UgoiraSizeBucket.CARD) }
        until { host.wholeRequests == 2 }
        host.release()
        assertEquals(2, next.await().getOrThrow().frames.size)
        assertEquals(emptyList<String>(), host.ranges)
    }

    @Test
    fun `a preload sharing a download that a load discards as damaged downloads it again and succeeds (ADR 0239)`() = spoolTest {
        val host = ScriptedMediaHost(damaged).apply {
            holdWholeAfter = firstEnd.toLong()
            onRequest = { _, _ -> if (wholeRequests > 1) bytes = zip }
        }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)
        val warming = async { client.warmArchive("shared") }
        until { host.heldBodies.get() == 1 }

        val failure = client.observeLoad("shared", UgoiraSizeBucket.CARD).first().exceptionOrNull()

        assertTrue("$failure", failure is UgoiraFrameDamaged)
        assertEquals("the load joined the preload's download", 1, host.wholeRequests)
        host.release()
        assertTrue(warming.await())
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `damage read from a download that restarted before the discard leaves the newer download cached (ADR 0237, 0239)`() = spoolTest {
        val host = ScriptedMediaHost(damaged).apply {
            stalls = 1
            stallAfter = firstEnd.toLong()
        }
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host, decode = { source, frames, _, _ ->
            val damage = runCatching { source.frame(frames[0]) }.exceptionOrNull()
            assertTrue("$damage", damage is UgoiraFrameDamaged)
            host.bytes = zip
            host.etag = "\"v2\""
            until { directory.spoolFiles().any { !it.name.endsWith(".part") } }
            throw checkNotNull(damage)
        })

        val failure = client.load("restarted", UgoiraSizeBucket.CARD).exceptionOrNull()

        assertTrue("$failure", failure is UgoiraFrameDamaged)
        val cached = directory.spoolFiles().single()
        assertFalse(cached.name.endsWith(".part"))
        assertTrue(zip.contentEquals(cached.readBytes()))
    }

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val POLL_MS = 10L
        const val TIMEOUT_MS = 25_000L
    }
}
