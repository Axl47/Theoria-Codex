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
import java.io.IOException
import java.util.concurrent.CountDownLatch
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
import org.junit.Assert.assertNull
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

        val playbacks = mutableListOf<UgoiraPlayback>()
        val collecting = launch { client.observeLoad("streamed", UgoiraSizeBucket.CARD).collect { playbacks += it.getOrThrow() } }
        until { host.heldBodies.get() == 1 && playbacks.isNotEmpty() }

        val partial = playbacks.first()
        assertEquals(1, partial.frames.size)
        assertFalse(partial.isComplete)
        assertTrue(partial.streamed)
        host.release()
        collecting.join()
        assertEquals(2, playbacks.last().frames.size)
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
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = centralDirectoryStart(zip) }
        val secondRead = CompletableDeferred<Unit>()
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host, decode = { source, frames, size, publish ->
            val watched = object : UgoiraFrameSource by source {
                override suspend fun frame(spec: UgoiraFrameSpec) = source.frame(spec).also { if (spec == frames[1]) secondRead.complete(Unit) }
            }
            decodeUgoiraFrames(watched, frames, size, publish)
        })
        val playbacks = mutableListOf<UgoiraPlayback>()
        val collecting = launch { client.observeLoad("mixed", UgoiraSizeBucket.CARD).collect { playbacks += it.getOrThrow() } }
        until { host.heldBodies.get() == 1 && playbacks.isNotEmpty() }
        delay(SETTLE_MS)
        assertFalse(secondRead.isCompleted)
        assertTrue(playbacks.single().streamed)

        host.release()
        collecting.join()
        assertTrue(secondRead.isCompleted)
        assertEquals(2, playbacks.last().frames.size)
        client.releaseMemoryCaches()
        assertEquals(2, client.load("mixed", UgoiraSizeBucket.CARD).getOrThrow().frames.size)

        assertEquals(1, synchronized(host.requests) { host.requests.size })
    }

    @Test
    fun `a later frame that fails its checksum after the download completed mid-decode discards the archive on that load (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val zip = frameZip("0001.png", "0002.png")
        val secondFrameLastByte = centralDirectoryStart(zip).toInt() - 1
        val damaged = zip.copyOf().also { it[secondFrameLastByte] = (it[secondFrameLastByte] + 1).toByte() }
        val host = ScriptedMediaHost(damaged).apply { holdWholeAfter = firstFrameEnd(damaged) }
        val firstRead = CompletableDeferred<Boolean>()
        val gate = CompletableDeferred<Unit>()
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host, decode = { source, frames, _, _ ->
            source.frame(frames[0])
            firstRead.complete(source.streamed)
            gate.await()
            source.frame(frames[1])
            error("the damaged frame must not be handed over")
        })
        val result = async { client.load("late", UgoiraSizeBucket.CARD) }
        assertTrue(firstRead.await())
        host.release()
        until { directory.spoolFiles().any { !it.name.endsWith(".part") } }

        gate.complete(Unit)

        assertTrue(result.await().isFailure)
        assertEquals(emptyList<File>(), directory.spoolFiles())
    }

    @Test
    fun `a swipe neighbour's frame-list request waits behind prefetch traffic for its own admission turn (ADR 0239)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val metadataRequests = AtomicInteger()
        val client = temporaryFolder.fixtureClient(host = host, admission = admission, metadataFetcher = { postId, token ->
            metadataRequests.incrementAndGet()
            perPostMetadata()(postId, token)
        })
        val gate = occupySpeculativeTurn(admission)

        val warming = async { client.warmArchive("neighbour", MutableStateFlow(AdmissionRole.NEXT_SWIPE)) }
        until { admission.waitingSteps == 1 }
        assertEquals(0, metadataRequests.get())

        gate.complete(Unit)
        assertTrue(warming.await())
        assertEquals(1, metadataRequests.get())
    }

    @Test
    fun `an open page's frame-list request that is demoted mid-flight holds a speculative turn until it answers (ADR 0239)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val fetching = CompletableDeferred<Unit>()
        val answer = CountDownLatch(1)
        val client = temporaryFolder.fixtureClient(admission = admission, metadataFetcher = { postId, token ->
            fetching.complete(Unit)
            answer.await()
            perPostMetadata()(postId, token)
        })
        val role = MutableStateFlow(AdmissionRole.ACTIVE)
        val loading = async { client.observeLoad("demoted", UgoiraSizeBucket.VIEWER, role).first { it.isFailure || it.getOrThrow().isComplete } }
        fetching.await()
        role.value = AdmissionRole.NEXT_SWIPE
        delay(SETTLE_MS)

        val other = launch { admission.admitted(MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)) {} }
        delay(SETTLE_MS)
        assertFalse(other.isCompleted)

        answer.countDown()
        assertTrue(loading.await().isSuccess)
        other.join()
    }

    @Test
    fun `an answer that is not a ZIP fails on the first download (ADR 0239)`() = spoolTest {
        val host = ScriptedMediaHost("<html></html>".toByteArray())
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory, host = host)

        assertTrue(client.load("page", UgoiraSizeBucket.CARD).isFailure)

        assertEquals(1, host.requests.size)
        assertEquals(emptyList<File>(), directory.spoolFiles())
    }

    @Test
    fun `a swipe neighbour's archive download waits behind prefetch traffic and is promoted mid-wait when it becomes the open page (ADR 0239)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(host = host, admission = admission, metadataCache = heldMetadata("neighbour"))
        val gate = occupySpeculativeTurn(admission)
        val role = MutableStateFlow(AdmissionRole.NEXT_SWIPE)

        val warming = async { client.warmArchive("neighbour", role) }
        until { admission.waitingSteps == 1 }
        assertTrue(host.requestsFor("neighbour").isEmpty())

        role.value = AdmissionRole.ACTIVE

        assertTrue(warming.await())
        assertEquals(1, host.requestsFor("neighbour").size)
        assertFalse(gate.isCompleted)
        gate.complete(Unit)
    }

    @Test
    fun `a visible feed card never waits behind a swipe neighbour's queued archive download (ADR 0239)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(
            host = host, admission = admission, metadataFetcher = perPostMetadata(), metadataCache = heldMetadata("neighbour"),
        )
        val gate = occupySpeculativeTurn(admission)
        val neighbour = async { client.warmArchive("neighbour", MutableStateFlow(AdmissionRole.NEXT_SWIPE)) }
        until { admission.waitingSteps == 1 }
        assertTrue(host.requestsFor("neighbour").isEmpty())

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
    fun `a streamed load reports complete only once the whole archive arrived, and the archive stays cached (ADR 0239)`() = spoolTest {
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
    fun `local records the central directory does not list are replaced at completion by the listed frames, the ones a cold load plays (ADR 0239)`() = spoolTest {
        val zip = buildZip(
            listOf(
                ZipPart("0001.png", pngFrame(sizePx = SHADOWED_PX), listed = false),
                ZipPart("0002.png", pngFrame(sizePx = SHADOWED_PX), listed = false),
                ZipPart("0001.png", pngFrame(sizePx = LISTED_PX)),
                ZipPart("0002.png", pngFrame(sizePx = LISTED_PX)),
            ),
        )
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = centralDirectoryStart(zip) }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)
        val playbacks = mutableListOf<UgoiraPlayback>()
        val collecting = launch { client.observeLoad("shadowed", UgoiraSizeBucket.CARD).collect { playbacks += it.getOrThrow() } }
        until { playbacks.isNotEmpty() }
        assertEquals(SHADOWED_PX, playbacks.first().frames.first().bitmap.width)
        assertTrue(playbacks.first().streamed)

        host.release()
        collecting.join()

        assertEquals(listOf(LISTED_PX, LISTED_PX), playbacks.last().frames.map { it.bitmap.width })
        client.releaseMemoryCaches()
        assertEquals(listOf(LISTED_PX, LISTED_PX), client.load("shadowed", UgoiraSizeBucket.CARD).getOrThrow().frames.map { it.bitmap.width })
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `local records the central directory does not list never fail a streamed load, even unnamed or undecodable ones, so it plays what a cold load plays (ADR 0239)`() = spoolTest {
        listOf(
            ZipPart("extra.png", pngFrame(), listed = false),
            ZipPart("0001.png", byteArrayOf(1, 2, 3), listed = false),
        ).forEach { shadow ->
            val zip = buildZip(listOf(shadow, ZipPart("0001.png", pngFrame(sizePx = LISTED_PX)), ZipPart("0002.png", pngFrame(sizePx = LISTED_PX))))
            val host = ScriptedMediaHost(zip).apply { holdWholeAfter = centralDirectoryStart(zip) }
            val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)
            val loading = async { client.load("shadow-${shadow.name}", UgoiraSizeBucket.CARD) }
            until { host.heldBodies.get() == 1 }
            assertFalse(loading.isCompleted)

            host.release()

            assertEquals(listOf(LISTED_PX, LISTED_PX), loading.await().getOrThrow().frames.map { it.bitmap.width })
            assertEquals(1, host.wholeRequests)
        }
    }

    @Test
    fun `a bad unlisted copy read while streaming discards nothing, and the same load then plays the listed frames (ADR 0239)`() = spoolTest {
        val shadow = ZipPart("0001.png", pngFrame(sizePx = SHADOWED_PX), listed = false)
        val zip = buildZip(listOf(shadow, ZipPart("0001.png", pngFrame(sizePx = LISTED_PX)), ZipPart("0002.png", pngFrame(sizePx = LISTED_PX))))
        val shadowDataStart = LOCAL_HEADER_BYTES + shadow.name.length
        zip[shadowDataStart] = (zip[shadowDataStart] + 1).toByte()
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = centralDirectoryStart(zip) }
        val streamedDamage = CompletableDeferred<Unit>()
        val client = temporaryFolder.fixtureClient(directory, frames = twoFrames, host = host, decode = { source, frames, size, publish ->
            val watched = object : UgoiraFrameSource by source {
                override suspend fun frame(spec: UgoiraFrameSpec) = try {
                    source.frame(spec)
                } catch (damage: UgoiraArchiveDamaged) {
                    streamedDamage.complete(Unit)
                    throw damage
                }
            }
            decodeUgoiraFrames(watched, frames, size, publish)
        })
        val loading = async { client.load("bad-shadow", UgoiraSizeBucket.CARD) }
        streamedDamage.await()
        delay(SETTLE_MS)
        assertFalse(loading.isCompleted)
        assertEquals(1, directory.spoolFiles().count { it.name.endsWith(".part") })

        host.release()

        assertEquals(listOf(LISTED_PX, LISTED_PX), loading.await().getOrThrow().frames.map { it.bitmap.width })
        assertEquals(1, host.wholeRequests)
        assertTrue(zip.contentEquals(directory.spoolFiles().single().readBytes()))
    }

    @Test
    fun `frames play in the frame list's order, not the order the archive stores them (ADR 0239)`() = spoolTest {
        val zip = buildZip(listOf(ZipPart("0002.png", pngFrame(sizePx = 2)), ZipPart("0001.png", pngFrame(sizePx = LISTED_PX))))
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = ScriptedMediaHost(zip))

        val playback = client.load("reversed", UgoiraSizeBucket.CARD).getOrThrow()

        assertEquals(listOf(LISTED_PX, 2), playback.frames.map { it.bitmap.width })
    }

    @Test
    fun `a one-frame archive whose frame streamed in time keeps loading past the first-frame deadline while its tail arrives (ADR 0239)`() = spoolTest {
        val zip = frameZip("0001.png")
        val host = ScriptedMediaHost(zip).apply { holdWholeAfter = centralDirectoryStart(zip) }
        val decoded = CompletableDeferred<Unit>()
        val client = temporaryFolder.fixtureClient(timeoutMs = SHORT_DEADLINE_MS, host = host, decode = { source, frames, size, publish ->
            decodeUgoiraFrames(source, frames, size) { playback -> decoded.complete(Unit); publish(playback) }
        })
        val results = mutableListOf<Result<UgoiraPlayback>>()
        val collecting = launch { client.observeLoad("single", UgoiraSizeBucket.CARD).collect { results += it } }
        decoded.await()
        until { host.heldBodies.get() == 1 }
        delay(SHORT_DEADLINE_MS + SETTLE_MS)
        assertTrue(firstFrameEnd(zip) <= centralDirectoryStart(zip))
        assertTrue("$results", results.isEmpty())

        host.release()
        collecting.join()

        assertTrue(results.single().getOrThrow().isComplete)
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
    fun `a frame list from an oversized response is saved as a small record, so a fresh client plays the cached archive without credentials (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val padded = """{"padding":"${"x".repeat(OVERSIZED_RESPONSE_CHARS)}","ugoira_metadata":{"zip_urls":{"medium":"https://example.test/padded.zip"},"frames":[{"file":"0001.png","delay":50}]}}"""
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val first = temporaryFolder.fixtureClient(directory, host = host, metadataFetcher = { _, _ -> TextResponse(200, padded) })
        assertTrue(first.load("padded", UgoiraSizeBucket.CARD).isSuccess)
        assertTrue(File(directory, "metadata/padded.json").length() < padded.length)

        val fresh = temporaryFolder.fixtureClient(
            directory,
            host = host,
            credentials = CancellingCredentialsProvider(CancellationException("no credentials")),
            metadataFetcher = { _, _ -> error("no frame-list request expected") },
        )

        assertTrue(fresh.load("padded", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, host.wholeRequests)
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

    @Test
    fun `clearing the cache while a preload waits for its first byte keeps that archive's frame list, so a fresh client plays it without credentials (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val failing: (String, String) -> TextResponse = { _, _ -> error("no frame-list request expected") }
        val client = temporaryFolder.fixtureClient(
            directory, host = host, admission = admission, metadataFetcher = failing, metadataCache = heldMetadata("queued"),
        )
        val gate = occupySpeculativeTurn(admission)
        val warming = async { client.warmArchive("queued", MutableStateFlow(AdmissionRole.NEXT_SWIPE)) }
        until { admission.waitingSteps == 1 }
        assertTrue(directory.spoolFiles().isEmpty())

        assertFalse(client.clearDisposableCache())
        gate.complete(Unit)
        assertTrue(warming.await())

        val fresh = temporaryFolder.fixtureClient(
            directory,
            host = host,
            credentials = CancellingCredentialsProvider(CancellationException("no credentials")),
            metadataFetcher = failing,
        )
        assertTrue(fresh.load("queued", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `a saved frame list whose archive is no longer cached is fetched again, so an edited post never sticks to its old archive address (ADR 0239)`() = spoolTest {
        val directory = temporaryFolder.newFolder()
        val saved = File(directory, "metadata/edited.json").apply { parentFile.mkdirs(); writeText(perPostMetadata()("gone", "").body) }
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(directory, host = host, metadataFetcher = perPostMetadata())
        assertTrue(saved.readText().contains("gone.zip"))

        assertTrue(client.load("edited", UgoiraSizeBucket.CARD).isSuccess)

        assertTrue(host.requestsFor("gone").isEmpty())
        assertEquals(1, host.requestsFor("edited").size)
        assertTrue(saved.readText().contains("edited.zip"))
    }

    @Test
    fun `a transfer that restarts with another version replays from that version's frame 1, never mixing frames of both (ADR 0239)`() = spoolTest {
        val old = buildZip(listOf(ZipPart("0001.png", noisyPng(OLD_PX, seed = 1)), ZipPart("0002.png", noisyPng(OLD_PX, seed = 2))))
        val new = buildZip(listOf(ZipPart("0001.png", noisyPng(NEW_PX, seed = 3)), ZipPart("0002.png", noisyPng(NEW_PX, seed = 4))))
        val host = ScriptedMediaHost(old).apply { holdWholeAfter = firstFrameEnd(old) }
        val client = temporaryFolder.fixtureClient(frames = twoFrames, host = host)
        val role = MutableStateFlow(AdmissionRole.VISIBLE_CARD)
        val firstShown = CompletableDeferred<Unit>()
        val shown = async {
            client.observeLoad("restart", UgoiraSizeBucket.CARD, role)
                .transformWhile { result -> emit(result.getOrThrow()); firstShown.complete(Unit); !result.getOrThrow().isComplete }
                .toList()
        }
        firstShown.await()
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
        val old = frameZip("0001.png", "0002.png")
        val replacement = buildZip(listOf(ZipPart("0001.png", pngFrame(color = REPLACED_COLOR)), ZipPart("0002.png", pngFrame(color = REPLACED_COLOR))))
        val revoked = CompletableDeferred<Unit>()
        val host = ScriptedMediaHost(old).apply {
            truncateAt = firstFrameEnd(old).toInt()
            onRequest = { request, _ ->
                val token = request.header("Authorization")
                status = if (token == "Bearer access" && revoked.isCompleted) HTTP_UNAUTHORIZED else null
                if (token == "Bearer access") revoked.complete(Unit)
                if (token == "Bearer fresh") {
                    bytes = replacement
                    truncateAt = null
                }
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
        assertNull(host.requests.last().header("Range"))
        val archive = File(directory, "archives").listFiles().orEmpty().single { it.isFile }
        assertArrayEquals(replacement, archive.readBytes())
    }

    @Test
    fun `GIF spool eviction and either spool's clear leave the other spool's files alone (ADR 0239)`() = spoolTest {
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

        gifSpool.awaitQuiescent()
        val gifFiles = gifDirectory.listFiles().orEmpty().map(File::getName).toSet()
        assertEquals(1, gifFiles.size)
        assertEquals(archives, File(ugoiraDirectory, "archives").listFiles().orEmpty().map(File::getName).toSet())
        assertTrue(client.clearDisposableCache())
        assertEquals(gifFiles, gifDirectory.listFiles().orEmpty().map(File::getName).toSet())
        assertEquals(0L, client.disposableCacheBytes())

        assertTrue(client.load("again", UgoiraSizeBucket.CARD).isSuccess)
        val reloaded = File(ugoiraDirectory, "archives").listFiles().orEmpty().map(File::getName).toSet()
        gifSpool.clear()
        assertEquals(1, reloaded.size)
        assertEquals(reloaded, File(ugoiraDirectory, "archives").listFiles().orEmpty().map(File::getName).toSet())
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

    private fun heldMetadata(postId: String) =
        PixivUgoiraMetadataCache().apply { put(postId, perPostMetadata()(postId, "").body) }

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
        const val SHORT_DEADLINE_MS = 3_000L
        const val SHADOWED_PX = 2
        const val OVERSIZED_RESPONSE_CHARS = 70_000
        const val LISTED_PX = 4
        const val LOCAL_HEADER_BYTES = 30
        const val REPLACED_COLOR = 0xFF993366.toInt()
        const val POLL_MS = 10L
        const val TIMEOUT_MS = 20_000L
    }
}
