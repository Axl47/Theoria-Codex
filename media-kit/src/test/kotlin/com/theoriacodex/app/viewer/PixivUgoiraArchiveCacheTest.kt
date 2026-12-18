package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PixivUgoiraArchiveCacheTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `clearing the disposable cache while an archive downloads keeps it and reports false, so the owner can clear again later (ADR 0108, 0112)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png")).apply { holdWholeAfter = 0 }
        val client = temporaryFolder.fixtureClient(directory, host = host)
        val warming = async { client.warmArchive("busy") }
        awaitUntil { host.heldBodies.get() == 1 }

        assertFalse(client.clearDisposableCache())

        host.release()
        assertTrue(warming.await())
        assertEquals(1, host.wholeRequests)
        assertEquals(1, directory.spoolFiles().size)
        assertTrue(client.clearDisposableCache())
        assertEquals(emptyList<File>(), directory.spoolFiles())
    }

    @Test
    fun `clearing the disposable cache reports false while a frame list it could not delete is left behind (ADR 0108, 0112)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory)
        assertTrue(client.warmArchive("listed"))
        val metadata = File(directory, "metadata")
        assertTrue("the warm saved a frame list", metadata.listFiles().orEmpty().any(File::isFile))

        assumeFalse("root deletes from a read-only folder", System.getProperty("user.name") == "root")
        assertTrue(metadata.setWritable(false))
        try {
            assertFalse(client.clearDisposableCache())
        } finally {
            metadata.setWritable(true)
        }
        assertTrue(client.clearDisposableCache())
    }

    @Test
    fun `sampling a cached archive keeps its place in the eviction order, so the archive played after it outlives it (ADR 0107)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(
            directory, host = host, archiveCacheMaxFiles = 2,
            metadataFetcher = { postId, _ -> fixtureMetadata(framesJson("0001.png"), "https://example.test/$postId.zip") },
        )
        assertTrue(client.warmArchive("older"))
        delay(CLOCK_STEP_MS)
        assertTrue(client.warmArchive("recent"))
        delay(CLOCK_STEP_MS)
        assertTrue(client.sampleFrames("older", count = 1, sizePx = 2, NetworkBudget(maxBytes = 1L shl 20)) is FrameSample.Frames)
        assertEquals(2, host.requests.size)
        delay(CLOCK_STEP_MS)

        assertTrue(client.warmArchive("newest"))

        awaitUntil { directory.spoolFiles().size == 2 }
        assertTrue(client.warmArchive("recent"))
        assertEquals(3, host.requests.size)
        assertTrue(client.warmArchive("older"))
        assertEquals(4, host.requests.size)
    }

    @Test
    fun `a damaged archive that fails validation is discarded, while one over a reader limit stays cached (ADR 0112, 0239)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory, frames = framesJson("0001.png", "0002.png"))

        assertTrue(client.load("partial", UgoiraSizeBucket.CARD).isFailure)

        assertEquals(emptyList<File>(), directory.spoolFiles())

        val inflating = File(temporaryFolder.newFolder(), "inflating.zip")
        ZipOutputStream(FileOutputStream(inflating)).use { zip ->
            zip.putNextEntry(ZipEntry("0001.png"))
            val block = ByteArray(64 * 1024)
            repeat((UGOIRA_MAX_FRAME_EXPANDED_BYTES / block.size).toInt() + 1) { zip.write(block) }
            zip.closeEntry()
        }
        val host = ScriptedMediaHost(inflating.readBytes())
        val bomb = temporaryFolder.fixtureClient(directory, host = host)
        repeat(2) { assertTrue(bomb.load("inflating", UgoiraSizeBucket.CARD).isFailure) }
        assertEquals(1, directory.spoolFiles().size)
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `a complete archive whose decode fails without damage stays cached and plays on the next load (ADR 0112, 0239)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val decodes = AtomicInteger()
        val client = temporaryFolder.fixtureClient(directory, host = host, decode = { source, frames, size, publish ->
            if (decodes.incrementAndGet() == 1) {
                source.frame(frames.first())
                throw IOException("undecodable frame")
            }
            decodeUgoiraFrames(source, frames, size, publish)
        })
        assertTrue(client.warmArchive("undecodable"))
        assertEquals(1, directory.spoolFiles().size)

        assertTrue(client.load("undecodable", UgoiraSizeBucket.CARD).isFailure)
        assertEquals(1, directory.spoolFiles().size)

        assertTrue(client.load("undecodable", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `an offline copy of an archive with a frame that cannot inflate or fails its checksum fails, leaves no copy and discards the archive (ADR 0230, 0239)`() = runIo {
        listOf(ZipLayout.SIZED_DEFLATED, ZipLayout.SIZED_STORED).forEach { layout ->
            val directory = temporaryFolder.newFolder()
            val damaged = File(temporaryFolder.newFolder(), "damaged.zip").apply {
                writeBytes(frameZip("0001.png", "0002.png", layout = layout))
                damageEntryData(this, "0002.png")
            }
            val client = temporaryFolder.fixtureClient(
                directory,
                frames = framesJson("0001.png", "0002.png"),
                host = ScriptedMediaHost(damaged.readBytes()),
            )
            val offline = File(temporaryFolder.newFolder(), "animation.zip")

            assertTrue("$layout", runCatching { client.copyArchiveForOffline("damaged", offline) }.isFailure)

            assertFalse("$layout", offline.exists())
            assertFalse("$layout", ugoiraMetadataFile(offline).exists())
            assertEquals("$layout", emptyList<File>(), directory.spoolFiles())
        }
    }

    @Test
    fun `a saved offline copy whose stored frame has a flipped byte still plays, as it did before ADR 0239`() = runIo {
        val saved = File(temporaryFolder.newFolder("saved"), "animation.zip").apply {
            writeBytes(frameZip("0001.png", layout = ZipLayout.SIZED_STORED))
            damageEntryData(this, "0001.png")
        }
        writeUgoiraFrameMetadata(saved, listOf(UgoiraFrameSpec("0001.png", 50)))
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(host = host, offlineArchiveLookup = { saved })

        assertEquals(1, client.load("saved", UgoiraSizeBucket.CARD).getOrThrow().frames.size)

        assertEquals(0, host.requests.size)
    }

    @Test
    fun `a saved copy whose frame does not decompress plays from a fresh download and is left as it is (ADR 0239)`() = runIo {
        val good = frameZip("0001.png", "0002.png", layout = ZipLayout.SIZED_DEFLATED)
        val broken = good.copyOf().also { it[(firstFrameEnd(good) + 30 + "0002.png".length).toInt()] = 0x07 }
        val saved = File(temporaryFolder.newFolder("saved"), "animation.zip").apply {
            writeBytes(broken)
            writeUgoiraFrameMetadata(this, listOf(UgoiraFrameSpec("0001.png", 50), UgoiraFrameSpec("0002.png", 50)))
        }
        val host = ScriptedMediaHost(good).apply { holdWholeAfter = 0 }
        val client = temporaryFolder.fixtureClient(host = host, frames = framesJson("0001.png", "0002.png"), offlineArchiveLookup = { saved })

        val playbacks = mutableListOf<UgoiraPlayback>()
        val collecting = launch { client.observeLoad("saved", UgoiraSizeBucket.CARD).collect { playbacks += it.getOrThrow() } }
        awaitUntil { host.heldBodies.get() == 1 && playbacks.isNotEmpty() }
        val fromCopy = playbacks.last()
        assertEquals(1, fromCopy.frames.size)
        host.release()
        collecting.join()

        val playback = playbacks.last()
        assertTrue(playback.isComplete)
        assertEquals(2, playback.frames.size)
        assertNotSame(fromCopy.frames.first().bitmap, playback.frames.first().bitmap)
        assertEquals(playback, client.cached("saved", UgoiraSizeBucket.CARD))
        assertEquals(1, host.wholeRequests)
        assertEquals(broken.toList(), saved.readBytes().toList())
    }

    @Test
    fun `a saved offline copy whose stored frame has a flipped byte still samples, as it did before ADR 0239`() = runIo {
        val saved = File(temporaryFolder.newFolder("saved"), "animation.zip").apply {
            writeBytes(frameZip("0001.png", layout = ZipLayout.SIZED_STORED))
            damageEntryData(this, "0001.png")
        }
        writeUgoiraFrameMetadata(saved, listOf(UgoiraFrameSpec("0001.png", 50)))
        val before = saved.readBytes()
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(host = host, offlineArchiveLookup = { saved })

        assertTrue(client.sampleFrames("saved", count = 1, sizePx = 2, NetworkBudget(maxBytes = 1L shl 20)) is FrameSample.Frames)

        assertEquals(0, host.requests.size)
        assertEquals(before.toList(), saved.readBytes().toList())
    }

    @Test
    fun `an offline copy onto its own source whose frame fails its checksum fails and leaves that file (ADR 0239)`() = runIo {
        val saved = File(temporaryFolder.newFolder("saved"), "animation.zip").apply {
            writeBytes(frameZip("0001.png", layout = ZipLayout.SIZED_STORED))
            damageEntryData(this, "0001.png")
        }
        writeUgoiraFrameMetadata(saved, listOf(UgoiraFrameSpec("0001.png", 50)))
        val before = saved.readBytes()
        val client = temporaryFolder.fixtureClient(host = ScriptedMediaHost(before), offlineArchiveLookup = { saved })

        assertTrue(runCatching { client.copyArchiveForOffline("saved", saved) }.isFailure)

        assertEquals(before.toList(), saved.readBytes().toList())
    }

    @Test
    fun `a warm of an archive that lacks a listed frame reports failure and discards it, so the open page downloads it again (ADR 0112, 0239)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(directory, frames = framesJson("0001.png", "0002.png"), host = host)

        assertFalse(client.warmArchive("partial"))

        assertEquals(emptyList<File>(), directory.spoolFiles())
        host.bytes = frameZip("0001.png", "0002.png")
        assertEquals(2, client.load("partial", UgoiraSizeBucket.CARD).getOrThrow().frames.size)
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `an offline copy of an animation already saved offline copies that file without credentials or a download (ADR 0112)`() = runIo {
        val saved = File(temporaryFolder.newFolder("saved"), "animation.zip").apply { writeFramesZip(this, "0001.png") }
        writeUgoiraFrameMetadata(saved, listOf(UgoiraFrameSpec("0001.png", 50)))
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(
            host = host,
            credentials = CancellingCredentialsProvider(CancellationException("no credentials")),
            offlineArchiveLookup = { saved },
        )
        val copy = File(temporaryFolder.newFolder("copy"), "animation.zip")

        client.copyArchiveForOffline("saved", copy)

        assertEquals(saved.readBytes().toList(), copy.readBytes().toList())
        assertNotNull(readUgoiraFrameMetadata(copy))
        assertEquals(0, host.requests.size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a saved or cached archive the tagger cannot sample is final, and a damaged saved copy samples a fresh download (ADR 0107)`() = runIo {
        val oversized = buildZip(listOf(ZipPart("0001.png", ByteArrayOutputStream().also { output ->
            Bitmap.createBitmap(1, 9_000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, output)
        }.toByteArray())))
        fun saved(bytes: ByteArray) = File(temporaryFolder.newFolder(), "animation.zip").apply {
            writeBytes(bytes)
            writeUgoiraFrameMetadata(this, listOf(UgoiraFrameSpec("0001.png", 50)))
        }
        val budget = NetworkBudget(maxBytes = 1L shl 20)

        val savedOversized = saved(oversized)
        val savedHost = ScriptedMediaHost(frameZip("0001.png"))
        val savedClient = temporaryFolder.fixtureClient(host = savedHost, offlineArchiveLookup = { savedOversized })
        assertEquals(FrameSample.Unreadable, savedClient.sampleFrames("saved", count = 1, sizePx = 2, budget))
        assertEquals(0, savedHost.requests.size)

        val directory = temporaryFolder.newFolder()
        val cachedHost = ScriptedMediaHost(oversized)
        val cachedClient = temporaryFolder.fixtureClient(directory, host = cachedHost)
        assertTrue(cachedClient.warmArchive("cached"))
        assertEquals(FrameSample.Unreadable, cachedClient.sampleFrames("cached", count = 1, sizePx = 2, budget))
        assertEquals(1, cachedHost.wholeRequests)
        assertEquals(1, directory.spoolFiles().size)

        val unreadable = frameZip("0001.png", layout = ZipLayout.SIZED_DEFLATED).also { it[30 + "0001.png".length] = 0x07 }
        val savedDamaged = saved(unreadable)
        val damagedHost = ScriptedMediaHost(frameZip("0001.png"))
        val damagedClient = temporaryFolder.fixtureClient(host = damagedHost, offlineArchiveLookup = { savedDamaged })
        assertTrue(damagedClient.sampleFrames("damaged", count = 1, sizePx = 2, budget) is FrameSample.Frames)
        assertEquals(1, damagedHost.wholeRequests)
        assertEquals(unreadable.toList(), savedDamaged.readBytes().toList())
    }

    @Test
    fun `sampling a cached archive whose frame is damaged discards it (ADR 0107, 0112)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png", "0002.png", layout = ZipLayout.SIZED_DEFLATED))
        val client = temporaryFolder.fixtureClient(directory, frames = framesJson("0001.png", "0002.png"), host = host)
        assertTrue(client.warmArchive("cached"))
        val archive = directory.spoolFiles().single()
        damageEntryData(archive, "0002.png")

        val sample = client.sampleFrames("cached", count = 2, sizePx = 2, NetworkBudget(maxBytes = 1L shl 20))

        assertFalse(sample is FrameSample.Frames)
        assertEquals(1, host.wholeRequests)
        assertEquals(emptyList<File>(), directory.spoolFiles())
    }

    @Test
    fun `sampling a cached archive whose stored frame fails its checksum discards it (ADR 0239)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png", layout = ZipLayout.SIZED_STORED))
        val client = temporaryFolder.fixtureClient(directory, frames = framesJson("0001.png"), host = host)
        assertTrue(client.warmArchive("cached"))
        damageEntryData(directory.spoolFiles().single(), "0001.png")

        assertFalse(client.sampleFrames("cached", count = 1, sizePx = 2, NetworkBudget(maxBytes = 1L shl 20)) is FrameSample.Frames)

        assertEquals(emptyList<File>(), directory.spoolFiles())
    }

    @Test
    fun `sampling a fresh download whose stored frame fails its checksum shows nothing and caches nothing (ADR 0239)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val damaged = File(temporaryFolder.newFolder("source"), "animation.zip").apply {
            writeBytes(frameZip("0001.png", layout = ZipLayout.SIZED_STORED))
            damageEntryData(this, "0001.png")
        }
        val client = temporaryFolder.fixtureClient(directory, frames = framesJson("0001.png"), host = ScriptedMediaHost(damaged.readBytes()))

        assertFalse(client.sampleFrames("fresh", count = 1, sizePx = 2, NetworkBudget(maxBytes = 1L shl 20)) is FrameSample.Frames)

        assertEquals(emptyList<File>(), directory.spoolFiles())
    }

    @Test
    fun `an offline archive that fails validation is left untouched (ADR 0112)`() = runIo {
        val offline = File(temporaryFolder.newFolder("offline"), "animation.zip").apply { writeBytes(ByteArray(64) { 7 }) }
        writeUgoiraFrameMetadata(offline, listOf(UgoiraFrameSpec("0001.png", 50)))
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(host = host, offlineArchiveLookup = { offline })

        assertTrue(client.load("pinned", UgoiraSizeBucket.CARD).isSuccess)

        assertEquals(1, host.wholeRequests)
        assertEquals(ByteArray(64) { 7 }.toList(), offline.readBytes().toList())
    }

    @Test
    fun `an offline archive that fails to decode keeps its timing (ADR 0112)`() = runIo {
        val offline = File(temporaryFolder.newFolder("offline"), "animation.zip")
        temporaryFolder.fixtureClient().copyArchiveForOffline("pinned", offline)
        val reopened = PixivUgoiraClient(
            credentialsProvider = CancellingCredentialsProvider(CancellationException("Network was reached")),
            httpClient = UnusedHttpClient,
            archiveDirectory = temporaryFolder.newFolder("empty-cache"),
            offlineArchiveLookup = { offline },
            decode = { _, _, _, _ -> throw IOException("damaged frame") },
        )

        assertTrue(reopened.load("pinned", UgoiraSizeBucket.CARD).isFailure)

        assertTrue(offline.isFile)
        assertNotNull(readUgoiraFrameMetadata(offline))
    }

    @Test
    fun `pruning old frame lists keeps the one whose archive is still cached, so a fresh client plays it without credentials (ADR 0239)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(
            directory, host = host,
            metadataFetcher = { postId, _ -> fixtureMetadata(framesJson("0001.png"), "https://example.test/$postId.zip") },
        )
        assertTrue(client.warmArchive("kept"))
        val lists = File(directory, "metadata")
        val uncached = File(lists, "uncached.json").apply { writeText("{}") }
        repeat(UGOIRA_METADATA_MAX_FILES - 1) { File(lists, "newer-$it.json").writeText("{}") }

        assertTrue(client.warmArchive("newest"))

        assertFalse("pruning ran", uncached.exists())
        val fresh = temporaryFolder.fixtureClient(
            directory,
            host = host,
            credentials = CancellingCredentialsProvider(CancellationException("no credentials")),
        )
        assertTrue(fresh.load("kept", UgoiraSizeBucket.CARD).isSuccess)
    }

    @Test
    fun `an archive open before its first byte keeps its frame list while 256 other lists are written, so a fresh client plays it without credentials (ADR 0239)`() = runIo {
        val directory = temporaryFolder.newFolder()
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(
            directory, host = host, admission = admission, metadataFetcher = perPostMetadata(), metadataCache = heldMetadata("queued"),
        )
        val gate = occupySpeculativeTurn(admission)
        val warming = async { client.warmArchive("queued", MutableStateFlow(AdmissionRole.NEXT_SWIPE)) }
        awaitUntil { admission.waitingSteps == 1 }
        val lists = File(directory, "metadata")
        assertTrue(File(lists, "queued.json").setLastModified(OLDEST_LIST_MS))
        val others = (1..UGOIRA_METADATA_MAX_FILES).map { File(lists, "other-$it.json").apply { writeText("{}") } }

        assertTrue(client.load("newest", UgoiraSizeBucket.CARD).isSuccess)
        assertTrue(others.none(File::exists))
        gate.complete(Unit)
        assertTrue(warming.await())

        val fresh = temporaryFolder.fixtureClient(
            directory,
            host = host,
            credentials = CancellingCredentialsProvider(CancellationException("no credentials")),
            metadataFetcher = { _, _ -> error("no frame-list request expected") },
        )
        assertTrue(fresh.load("queued", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, host.requestsFor("queued").size)
    }

    @Test
    fun `an archive over the compressed limit is not downloaded again (ADR 0112)`() = runIo {
        val host = ScriptedMediaHost(ByteArray((UGOIRA_MAX_COMPRESSED_BYTES + 1).toInt()))
        val client = temporaryFolder.fixtureClient(host = host)

        assertTrue(client.load("huge", UgoiraSizeBucket.CARD).isFailure)
        assertEquals(1, host.wholeRequests)
        assertEquals(FrameSample.Unreadable, client.sampleFrames("huge", count = 2, sizePx = 2, NetworkBudget(maxBytes = 1L shl 20)))
        assertEquals(2, host.wholeRequests)
    }

    private companion object {
        const val CLOCK_STEP_MS = 5L
        const val OLDEST_LIST_MS = 1_000L
    }
}
