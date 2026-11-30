package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.app.media.spool.SpoolBudget
import com.theoriacodex.app.media.spool.SpoolRequest
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.pixiv.PixivUgoiraMetadataCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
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
class PixivUgoiraSpoolTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val twoFrames = framesJson("0001.png", "0002.png")

    @Test
    fun `frame 1 plays from the archive's prefix while the rest is still downloading, and says it streamed (ADR 0239)`() = spoolTest {
        val zip = frameZip("0001.png", "0002.png")
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = firstFrameEnd(zip) }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)

        val first = client.observeLoad("streamed", UgoiraSizeBucket.CARD).first()
        assertEquals(1, host.heldBodies.get())

        val partial = first.getOrThrow()
        assertEquals(1, partial.frames.size)
        assertFalse(partial.isComplete)
        assertTrue(partial.streamed)
        host.release()
        assertEquals(2, client.load("streamed", UgoiraSizeBucket.CARD).getOrThrow().frames.size)
    }

    @Test
    fun `an archive whose entries carry data descriptors shows nothing until it completes, then plays from its central directory (ADR 0239)`() = spoolTest {
        val zip = frameZip("0001.png", "0002.png", layout = ZipLayout.DESCRIPTOR_DEFLATED)
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = zip.size - CENTRAL_TAIL_BYTES.toLong() }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)
        val emissions = mutableListOf<Result<UgoiraPlayback>>()
        val collecting = launch { client.observeLoad("descriptor", UgoiraSizeBucket.CARD).collect { emissions += it } }

        until { host.heldBodies.get() == 1 }
        delay(SETTLE_MS)
        assertTrue(emissions.isEmpty())

        host.release()
        collecting.join()
        val playbacks = emissions.map { it.getOrThrow() }
        assertTrue(playbacks.last().isComplete)
        assertTrue(playbacks.none(UgoiraPlayback::streamed))
    }

    @Test
    fun `an entry the streamed reader cannot read waits for the complete archive and is never discarded, so a reader limit costs no second download (ADR 0239)`() = spoolTest {
        val zip = buildZip(listOf(ZipPart("0001.png", pngFrame()), ZipPart("0002.png", pngFrame(), descriptor = true)))
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = firstFrameEnd(zip) }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)
        val first = client.observeLoad("mixed", UgoiraSizeBucket.CARD).first().getOrThrow()
        assertTrue(first.streamed)

        host.release()
        assertEquals(2, client.load("mixed", UgoiraSizeBucket.CARD).getOrThrow().frames.size)
        client.releaseMemoryCaches()
        assertEquals(2, client.load("mixed", UgoiraSizeBucket.CARD).getOrThrow().frames.size)

        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `a streamed frame that fails its checksum fails the load as damage, the proof that allows discarding a running download (ADR 0239)`() = spoolTest {
        val zip = frameZip("0001.png", "0002.png")
        val end = firstFrameEnd(zip).toInt()
        val damaged = zip.copyOf().also { it[end - 1] = (it[end - 1] + 1).toByte() }
        val host = ScriptedMediaHost(damaged).apply { holdWholeAfter = end.toLong() }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)

        val failure = client.observeLoad("damaged", UgoiraSizeBucket.CARD).first().exceptionOrNull()

        assertEquals(1, host.heldBodies.get())
        assertTrue("$failure", failure is UgoiraFrameDamaged)
        host.release()
    }

    @Test
    fun `a swipe neighbour's preload, its frame-list request included, waits behind prefetch traffic and is promoted mid-wait when it becomes the open page (ADR 0239)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val metadataRequests = AtomicInteger()
        val client = temporaryFolder.fixtureClient(host = host, admission = admission, metadataFetcher = { postId, token ->
            metadataRequests.incrementAndGet()
            perPostMetadata()(postId, token)
        })
        val gate = occupySpeculativeTurn(admission)
        val role = MutableStateFlow(AdmissionRole.NEXT_SWIPE)

        val warming = async { client.warmArchive("neighbour", role) }
        until { admission.waitingSteps == 1 }
        assertEquals(0, metadataRequests.get())
        assertTrue(host.requestsFor("neighbour").isEmpty())

        role.value = AdmissionRole.ACTIVE

        assertTrue(warming.await())
        assertEquals(1, host.requestsFor("neighbour").size)
        assertFalse(gate.isCompleted)
        gate.complete(Unit)
    }

    @Test
    fun `a visible feed card never waits behind a swipe neighbour's preload (ADR 0239)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(host = host, admission = admission, metadataFetcher = perPostMetadata())
        val gate = occupySpeculativeTurn(admission)
        val neighbour = async { client.warmArchive("neighbour", MutableStateFlow(AdmissionRole.NEXT_SWIPE)) }
        until { admission.waitingSteps == 1 }

        assertTrue(client.load("card", UgoiraSizeBucket.CARD).isSuccess)

        assertEquals(1, admission.waitingSteps)
        assertTrue(host.requestsFor("neighbour").isEmpty())
        gate.complete(Unit)
        assertTrue(neighbour.await())
    }

    @Test
    fun `every visible Ugoira card on a mixed feed shows frame 1 while all of them still download, beside a visible GIF and prefetch traffic (ADR 0239)`() = spoolTest {
        val admission = MediaAdmission()
        val zip = frameZip("0001.png", "0002.png")
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = firstFrameEnd(zip) }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host, admission = admission, metadataFetcher = perPostMetadata(twoFrames))
        val gifHost = ScriptedMediaHost(ByteArray(GIF_BYTES) { 7 }).apply { holdWholeAfter = 1_000 }
        val gifSpool = MediaSpool(temporaryFolder.newFolder(), gifHost.client, admission = admission, accepts = {})
        val gif = launch { gifSpool.open(SpoolRequest(ScriptedMediaHost.URL, emptyMap()), AdmissionRole.VISIBLE_CARD) { it.awaitComplete() } }
        val prefetch = List(MAX_SPECULATIVE) { index ->
            launch { client.warmArchive("prefetch-$index", MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)) }
        }
        until { gifHost.heldBodies.get() == 1 && (0 until MAX_SPECULATIVE).count { host.requestsFor("prefetch-$it").isNotEmpty() } >= 2 }

        val firstFrames = List(CARDS) { CompletableDeferred<UgoiraPlayback>() }
        val hold = CompletableDeferred<Unit>()
        val cards = List(CARDS) { index ->
            launch {
                client.observeLoad("card-$index", UgoiraSizeBucket.CARD).collect { result ->
                    firstFrames[index].complete(result.getOrThrow())
                    hold.await()
                }
            }
        }

        val shown = firstFrames.awaitAll()
        assertTrue(shown.all { it.frames.size == 1 && it.streamed })
        assertTrue((0 until CARDS).all { host.requestsFor("card-$it").size == 1 })
        assertEquals(1, gifHost.heldBodies.get())
        hold.complete(Unit)
        host.release()
        gifHost.release()
        cards.joinAll()
        prefetch.joinAll()
        gif.join()
    }

    @Test
    fun `a streamed load reports complete only once the whole archive arrived and passed its central-directory check, so the archive stays cached (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val zip = frameZip("0001.png", "0002.png")
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = centralDirectoryStart(zip) }
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host)
        val emissions = mutableListOf<UgoiraPlayback>()
        val collecting = launch { client.observeLoad("tail", UgoiraSizeBucket.CARD).collect { emissions += it.getOrThrow() } }
        until { host.heldBodies.get() == 1 && emissions.isNotEmpty() }
        delay(SETTLE_MS)
        assertTrue(emissions.none { it.isComplete })

        host.release()
        collecting.join()

        assertTrue(emissions.last().isComplete)
        assertEquals(1, directory.spoolFiles().count { !it.name.endsWith(".part") })
        client.releaseMemoryCaches()
        assertTrue(client.load("tail", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `an entry the frame list does not name after the last frame fails a streamed load at completion and discards the archive (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val zip = buildZip(listOf(ZipPart("0001.png", pngFrame()), ZipPart("0002.png", pngFrame()), ZipPart("stray.png", pngFrame())))
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = centralDirectoryStart(zip) }
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host)
        val results = mutableListOf<Result<UgoiraPlayback>>()
        val collecting = launch { client.observeLoad("stray", UgoiraSizeBucket.CARD).collect { results += it } }
        until { results.isNotEmpty() }
        assertTrue(results.first().getOrThrow().streamed)

        host.release()
        collecting.join()

        assertTrue(results.last().isFailure)
        assertEquals(emptyList<File>(), directory.spoolFiles())
    }

    @Test
    fun `an archive played through a frame list another lookup already held is saved with that list, so a fresh client plays it without credentials (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val shared = PixivUgoiraMetadataCache().apply { put("held", fixtureMetadata(framesJson("0001.png")).body) }
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val failing: (String, String) -> TextResponse = { _, _ -> error("no frame-list request expected") }
        val first = temporaryFolder.fixtureClient(directory, host = host, metadataFetcher = failing, metadataCache = shared)
        assertTrue(first.load("held", UgoiraSizeBucket.CARD).isSuccess)

        val fresh = temporaryFolder.fixtureClient(
            directory,
            host = host,
            credentials = CancellingCredentialsProvider(CancellationException("no credentials")),
            metadataFetcher = failing,
        )

        assertTrue(fresh.load("held", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `a transfer that restarts with another version replays from that version's frame 1, never mixing frames of both (ADR 0239)`() = spoolTest {
        val old = buildZip(listOf(ZipPart("0001.png", noisyPng(OLD_PX, seed = 1)), ZipPart("0002.png", noisyPng(OLD_PX, seed = 2))))
        val new = buildZip(listOf(ZipPart("0001.png", noisyPng(NEW_PX, seed = 3)), ZipPart("0002.png", noisyPng(NEW_PX, seed = 4))))
        val host = ScriptedMediaHost(old).apply { holdWholeAfter = firstFrameEnd(old) }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)
        val role = MutableStateFlow(AdmissionRole.VISIBLE_CARD)
        val shown = async {
            client.observeLoad("restart", UgoiraSizeBucket.CARD, role)
                .transformWhile { result -> emit(result.getOrThrow()); !result.getOrThrow().isComplete }
                .toList()
        }
        until { host.heldBodies.get() == 1 }

        host.bytes = new
        host.etag = "\"v2\""
        role.value = AdmissionRole.ACTIVE
        until { host.heldBodies.get() >= 2 }
        host.release()

        val playbacks = shown.await()
        assertEquals(OLD_PX, playbacks.first().frames.single().bitmap.width)
        assertTrue(playbacks.all { playback -> playback.frames.map { it.bitmap.width }.distinct().size == 1 })
        assertEquals(listOf(NEW_PX, NEW_PX), playbacks.last().frames.map { it.bitmap.width })
    }

    @Test
    fun `the bearer token is sent with the archive request but never keys, names or enters a spool file (ADR 0239)`() = spoolTest {
        val zip = frameZip("0001.png")
        val host = ScriptedMediaHost(zip)
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory, host = host, credentials = TokenCredentials(SECRET_TOKEN))

        assertTrue(client.load("secret", UgoiraSizeBucket.CARD).isSuccess)

        assertEquals("Bearer $SECRET_TOKEN", host.requests.single().header("Authorization"))
        assertEquals(ugoiraArchiveRequest(FIXTURE_ZIP_URL, SECRET_TOKEN).key, ugoiraArchiveRequest(FIXTURE_ZIP_URL, "rotated").key)
        assertEquals(SpoolRequest(FIXTURE_ZIP_URL, ugoiraRequestHeaders("") - "Authorization").key, ugoiraArchiveRequest(FIXTURE_ZIP_URL, SECRET_TOKEN).key)
        val files = directory.walkTopDown().filter(File::isFile).toList()
        assertTrue(files.isNotEmpty())
        assertTrue(files.none { file -> SECRET_TOKEN in file.path || SECRET_TOKEN.toByteArray().containedIn(file.readBytes()) })
    }

    @Test
    fun `a token revoked mid-download fails the old answer, and the refreshed reopen fetches the archive again without splicing (ADR 0239)`() = spoolTest {
        val zip = frameZip("0001.png", "0002.png")
        val revoked = CompletableDeferred<Unit>()
        val host = ScriptedMediaHost(zip).apply {
            truncateAt = firstFrameEnd(zip).toInt()
            onRequest = { request, _ ->
                val token = request.header("Authorization")
                status = if (token == "Bearer access" && revoked.isCompleted) HTTP_UNAUTHORIZED else null
                if (token == "Bearer access") revoked.complete(Unit)
                if (token == "Bearer fresh") truncateAt = null
            }
        }
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host, credentials = SavingCredentialsProvider(), httpClient = RefreshingHttpClient)

        val playback = client.load("revoked", UgoiraSizeBucket.CARD).getOrThrow()

        assertEquals(2, playback.frames.size)
        val tokens = host.requests.map { it.header("Authorization") }
        assertEquals("Bearer access", tokens.first())
        assertTrue(tokens.count { it == "Bearer access" } >= 2)
        assertEquals("Bearer fresh", tokens.last())
        val archive = File(directory, "archives").listFiles().orEmpty().single { it.isFile }
        assertArrayEquals(zip, archive.readBytes())
    }

    @Test
    fun `the Ugoira spool and the GIF spool evict and clear only their own directories (ADR 0239)`() = spoolTest {
        val ugoiraDirectory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(ugoiraDirectory, host = ScriptedMediaHost(frameZip("0001.png")), metadataFetcher = perPostMetadata())
        repeat(3) { index -> assertTrue(client.load("post-$index", UgoiraSizeBucket.CARD).isSuccess) }
        val archives = File(ugoiraDirectory, "archives").listFiles().orEmpty().map(File::getName).toSet()
        assertEquals(3, archives.size)
        val gifDirectory = temporaryFolder.newFolder()
        val gifHost = ScriptedMediaHost(ByteArray(GIF_BYTES) { 7 }.also { "GIF89a".toByteArray().copyInto(it) })
        val gifSpool = MediaSpool(gifDirectory, gifHost.client, budget = SpoolBudget(maxBytes = GIF_BYTES.toLong(), maxFiles = 1))

        listOf("one", "two").forEach { name ->
            gifSpool.open(SpoolRequest("https://media.test/$name.gif", emptyMap()), AdmissionRole.VISIBLE_CARD) { it.awaitComplete() }
        }

        val gifFiles = gifDirectory.listFiles().orEmpty().map(File::getName).toSet()
        assertEquals(1, gifFiles.size)
        assertEquals(archives, File(ugoiraDirectory, "archives").listFiles().orEmpty().map(File::getName).toSet())
        assertTrue(client.clearDisposableCache())
        assertEquals(gifFiles, gifDirectory.listFiles().orEmpty().map(File::getName).toSet())
        assertEquals(0L, client.disposableCacheBytes())

        assertTrue(client.load("again", UgoiraSizeBucket.CARD).isSuccess)
        gifSpool.clear()
        assertTrue(client.disposableCacheBytes() > 0L)
    }

    @Test
    fun `the archive directory older builds wrote is deleted when the client starts (ADR 0239)`() = spoolTest {
        val retired = temporaryFolder.newFolder("theoria_codex", "pixiv", "ugoira")
        File(retired, "123.zip").writeBytes(frameZip("0001.png"))
        File(retired, "123.zip.json").writeText("{}")
        assertTrue(retired.isDirectory)

        temporaryFolder.fixtureClient(retiredArchiveDirectory = retired)

        until { !retired.exists() }
    }

    private fun perPostMetadata(frames: String = framesJson("0001.png")): (String, String) -> TextResponse =
        { postId, _ -> fixtureMetadata(frames, "https://example.test/$postId.zip") }

    private fun ScriptedMediaHost.requestsFor(postId: String) = synchronized(requests) { requests.filter { it.url.encodedPath == "/$postId.zip" } }

    private suspend fun CoroutineScope.occupySpeculativeTurn(admission: MediaAdmission): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        val holding = CompletableDeferred<Unit>()
        val transfer = admission.transfer()
        val consumer = transfer.join(AdmissionRole.DISTANT_PREFETCH)
        launch {
            transfer.withTurn {
                holding.complete(Unit)
                gate.await()
            }
            consumer.close()
        }
        holding.await()
        return gate
    }

    private fun centralDirectoryStart(zip: ByteArray): Long {
        val end = zip.size - END_OF_CENTRAL_DIRECTORY_BYTES
        return (0 until 4).sumOf { (zip[end + 16 + it].toLong() and 0xFF) shl (8 * it) }
    }

    private fun firstFrameEnd(zip: ByteArray): Long {
        fun u16(at: Int) = (zip[at].toLong() and 0xFF) or ((zip[at + 1].toLong() and 0xFF) shl 8)
        return 30L + u16(26) + u16(28) + (u16(18) or (u16(20) shl 16))
    }

    private fun noisyPng(sizePx: Int, seed: Int): ByteArray {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(IntArray(sizePx * sizePx) { random.nextInt() or OPAQUE }, 0, sizePx, 0, 0, sizePx, sizePx)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun ByteArray.containedIn(haystack: ByteArray): Boolean =
        (0..haystack.size - size).any { start -> indices.all { haystack[start + it] == this[it] } }

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private class TokenCredentials(private val token: String) : SourceCredentialsProvider {
        override suspend fun getPixivTokens() = PixivAuthTokens(token, "refresh", Long.MAX_VALUE)
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val OLD_PX = 600
        const val NEW_PX = 604
        const val OPAQUE = 0xFF shl 24
        const val SECRET_TOKEN = "tok-SECRET-7f3a91"
        const val CENTRAL_TAIL_BYTES = 40
        const val END_OF_CENTRAL_DIRECTORY_BYTES = 22
        const val GIF_BYTES = 64 * 1024
        const val CARDS = 4
        const val MAX_SPECULATIVE = 4
        const val SETTLE_MS = 300L
        const val POLL_MS = 10L
        const val TIMEOUT_MS = 20_000L
    }
}
