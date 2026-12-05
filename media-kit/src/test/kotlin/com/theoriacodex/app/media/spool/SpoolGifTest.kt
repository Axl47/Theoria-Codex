package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.tinyDelayGif
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpoolGifTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a reader's start path tells a new download, a join and a finished file apart (ADR 0227, 0235)`() = spoolTest {
        val gif = paddedGif(delays = listOf(5, 5, 5, 5))
        val host = ScriptedMediaHost(gif.bytes).apply { holdWholeAfter = gif.frameEnd.toLong() }
        val spool = spool(host)
        val firstPath = CompletableDeferred<MediaStartPath>()
        val first = scope.async { spool.open(request, AdmissionRole.VISIBLE_CARD) { lease -> firstPath.complete(lease.startPath()); lease.awaitComplete() } }
        firstPath.await()
        val joined = spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
            lease.views.first { it.contiguousPrefix >= gif.frameEnd }
            lease.startPath().also { host.release(); lease.awaitComplete() }
        }

        assertEquals(MediaStartPath.NETWORK, firstPath.await())
        first.await()
        assertEquals(MediaStartPath.JOINED, joined)
        assertEquals(MediaStartPath.CACHE, spool.open(request, AdmissionRole.VISIBLE_CARD) { it.startPath() })
        assertEquals(1, host.requests.size)
    }

    private fun spool(host: ScriptedMediaHost) = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val STALL_MS = 200L
    }
}

internal class PaddedGif(val bytes: ByteArray, val frameEnd: Int)

internal fun paddedGif(delays: List<Int>, padding: Int = PADDING_BYTES): PaddedGif {
    val fixture = tinyDelayGif(delays)
    val frameEnd = fixture.allDelayOffsets[1] - GRAPHIC_CONTROL_LEAD
    val comment = ByteArrayOutputStream().apply {
        write(byteArrayOf(0x21, 0xFE.toByte()))
        var left = padding
        while (left > 0) {
            val block = minOf(MAX_SUB_BLOCK, left)
            write(block)
            write(ByteArray(block) { 'x'.code.toByte() })
            left -= block
        }
        write(0)
    }.toByteArray()
    return PaddedGif(fixture.bytes.copyOf(frameEnd) + comment + fixture.bytes.copyOfRange(frameEnd, fixture.bytes.size), frameEnd)
}

private const val PADDING_BYTES = 1024 * 1024
private const val GRAPHIC_CONTROL_LEAD = 4
private const val MAX_SUB_BLOCK = 255
