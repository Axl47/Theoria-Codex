package com.theoriacodex.app.viewer

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.ExportProvider
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PixivUgoiraExportTest {
    @get:Rule val temp = TemporaryFolder()

    private val names = List(FRAMES) { "%06d.png".format(it) }
    private val colors = List(FRAMES) { 0xFF000000.toInt() or (it + 1) * 0x102030 }
    private val zip = buildZip(names.mapIndexed { index, name -> ZipPart(name, pngFrame(colors[index])) })
    private lateinit var context: Context
    private lateinit var provider: ExportProvider

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = ExportProvider(temp.newFolder())
        provider.attachInfo(context, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
    }

    private enum class Moment { NONE, CANCEL, FAIL_ONCE, FAIL, CLEAR, DAMAGED_CACHE, DAMAGED_DOWNLOAD, UNDECODABLE }

    @Test
    fun `an export cancelled, failed or cleared at any frame publishes all of it or nothing and keeps a good archive (ADR 0300)`() = runIo {
        val random = Random(SEED)
        val plans = Moment.entries.map { it to 0 } + List(RANDOM_PLANS) { Moment.entries.random(random) to random.nextInt(FRAMES) }
        plans.forEachIndexed { round, (moment, at) ->
            val label = "round $round: $moment at frame $at"
            val served = when (moment) {
                Moment.DAMAGED_DOWNLOAD -> damagedAt(at)
                Moment.UNDECODABLE -> undecodableAt(at)
                else -> zip
            }
            val host = ScriptedMediaHost(served)
            val directory = temp.newFolder()
            val seen = mutableListOf<Int>()
            var attempts = 0
            var armed = true
            var cancel: () -> Unit = {}
            var client: PixivUgoiraClient? = null
            val encode: UgoiraMp4Encoder = { frames, descriptor, checkActive ->
                attempts++
                seen.clear()
                var previous: Bitmap? = null
                var index = 0
                frames { frame ->
                    previous?.let { assertTrue("$label: the frame before $index is still held", it.isRecycled) }
                    previous = frame.bitmap
                    assertFalse(label, frame.bitmap.isRecycled)
                    if (armed && index == at) when (moment) {
                        Moment.CANCEL -> cancel()
                        Moment.FAIL_ONCE -> {
                            armed = false
                            throw IOException("encoder failed once")
                        }
                        Moment.FAIL -> throw IOException("encoder failed")
                        Moment.CLEAR -> assertFalse(label, runBlocking { checkNotNull(client).clearDisposableCache() })
                        Moment.NONE, Moment.DAMAGED_CACHE, Moment.DAMAGED_DOWNLOAD, Moment.UNDECODABLE -> Unit
                    }
                    checkActive()
                    seen += frame.bitmap.getPixel(0, 0)
                    index++
                }
                FileOutputStream(descriptor).apply { write(seen.size); flush() }
            }
            val subject = PixivUgoiraClient(
                credentialsProvider = FixedCredentialsProvider,
                httpClient = UnusedHttpClient,
                archiveDirectory = directory,
                metadataFetcher = { _, _ -> fixtureMetadata(framesJson(*names.toTypedArray())) },
                encode = encode,
                downloadClient = host.client,
            ).also { client = it }
            if (moment == Moment.DAMAGED_CACHE) {
                assertTrue(label, subject.warmArchive("$round"))
                directory.spoolFiles().single().writeBytes(damagedAt(at))
            }

            val export = async(start = CoroutineStart.LAZY) { subject.exportToMp4(context, "$round", "title", "marker-$round") }
            cancel = { export.cancel() }
            export.join()

            when (moment) {
                Moment.CANCEL -> assertTrue(label, export.isCancelled)
                Moment.FAIL -> assertEquals(label, "encoder failed", export.await().exceptionOrNull()?.message)
                Moment.DAMAGED_DOWNLOAD -> assertTrue(label, export.await().exceptionOrNull() is UgoiraArchiveDamaged)
                Moment.UNDECODABLE -> assertEquals(label, "Pixiv ugoira frame dimensions exceed supported limits", export.await().exceptionOrNull()?.message)
                else -> {
                    val uri = export.await().getOrThrow()
                    assertEquals(label, colors, seen)
                    assertEquals(label, FRAMES, context.contentResolver.openInputStream(uri)?.use { it.read() })
                }
            }
            val published = moment !in listOf(Moment.CANCEL, Moment.FAIL, Moment.DAMAGED_DOWNLOAD, Moment.UNDECODABLE)
            assertEquals(label, if (published && moment != Moment.FAIL_ONCE) 1 else 0, provider.rowCount)
            assertEquals(label, if (moment == Moment.FAIL_ONCE) 1 else 0, privateExports().size)
            val encodes = when (moment) {
                Moment.FAIL_ONCE, Moment.FAIL, Moment.DAMAGED_CACHE -> 2
                else -> 1
            }
            assertEquals(label, encodes, attempts)
            assertEquals(label, if (moment == Moment.DAMAGED_CACHE) 2 else 1, host.wholeRequests)
            val kept = directory.spoolFiles().map { it.readBytes() }
            if (moment == Moment.DAMAGED_DOWNLOAD) {
                assertEquals(label, 0, kept.size)
            } else {
                assertTrue(label, served.contentEquals(kept.single()))
            }

            provider.clear()
            privateExports().forEach(File::delete)
        }
    }

    @Test
    fun `a damaged saved copy exports from the downloaded archive and is left as it is (ADR 0300)`() = runIo {
        for (index in listOf(0, FRAMES - 1)) {
            val broken = damagedAt(index)
            val offline = File(temp.newFolder(), "saved.zip").apply { writeBytes(broken) }
            writeUgoiraFrameMetadata(offline, names.map { UgoiraFrameSpec(it, delayMs = 50) })
            val host = ScriptedMediaHost(zip)
            val client = PixivUgoiraClient(
                credentialsProvider = FixedCredentialsProvider,
                httpClient = UnusedHttpClient,
                archiveDirectory = temp.newFolder(),
                metadataFetcher = { _, _ -> fixtureMetadata(framesJson(*names.toTypedArray())) },
                encode = { frames, descriptor, _ ->
                    var count = 0
                    frames { count++ }
                    FileOutputStream(descriptor).apply { write(count); flush() }
                },
                offlineArchiveLookup = { offline },
                downloadClient = host.client,
            )

            assertTrue(client.exportToMp4(context, "saved-$index", "title", "marker-saved-$index").isSuccess)
            assertEquals(1, host.wholeRequests)
            assertEquals(1, provider.rowCount)
            assertEquals(emptyList<File>(), privateExports())
            assertTrue(broken.contentEquals(offline.readBytes()))
            provider.clear()
        }
    }

    @Test
    fun `an export whose download stops sending fails without a destination (ADR 0300)`() = runIo {
        val host = ScriptedMediaHost(zip).apply {
            holdWholeAfter = 16
            holdRanges = true
        }
        val client = temp.fixtureClient(host = host, frames = framesJson(*names.toTypedArray()), idleTimeoutMs = 300)

        val failure = client.exportToMp4(context, "slow", "title", "marker-slow").exceptionOrNull()

        assertTrue(failure is AnimationDownloadTimedOut)
        assertEquals(0, provider.rowCount)
        assertEquals(emptyList<File>(), privateExports())
    }

    @Test
    fun `an archive that keeps arriving slowly finishes a warm, an offline copy and an export past the idle bound (ADR 0239)`() = runIo {
        val padded = buildZip(names.mapIndexed { index, name -> ZipPart(name, pngFrame(colors[index]) + Random(index).nextBytes(FRAME_PADDING)) })
        fun slowClient() = PixivUgoiraClient(
            credentialsProvider = FixedCredentialsProvider,
            httpClient = UnusedHttpClient,
            archiveDirectory = temp.newFolder(),
            metadataFetcher = { _, _ -> fixtureMetadata(framesJson(*names.toTypedArray())) },
            encode = { frames, descriptor, _ ->
                var count = 0
                frames { count++ }
                FileOutputStream(descriptor).apply { write(count); flush() }
            },
            downloadClient = ScriptedMediaHost(padded, bytesPerSecond = SLOW_BYTES_PER_SECOND).client,
            idleTimeoutMs = SLOW_IDLE_MS,
        )
        val offline = temp.newFile()

        assertTrue(slowClient().warmArchive("slow-warm"))
        slowClient().copyArchiveForOffline("slow-offline", offline)
        assertTrue(slowClient().exportToMp4(context, "slow-export", "title", "marker-slow-export").isSuccess)
        assertTrue(padded.contentEquals(offline.readBytes()))
        assertEquals(1, provider.rowCount)
    }

    @Test
    fun `encoding a damaged cached archive does not use up the new download's wait (ADR 0300)`() = runIo {
        val host = ScriptedMediaHost(zip)
        val directory = temp.newFolder()
        var attempts = 0
        val client = PixivUgoiraClient(
            credentialsProvider = FixedCredentialsProvider,
            httpClient = UnusedHttpClient,
            archiveDirectory = directory,
            metadataFetcher = { _, _ -> fixtureMetadata(framesJson(*names.toTypedArray())) },
            encode = { frames, descriptor, _ ->
                val slow = ++attempts == 1
                var count = 0
                frames { if (slow) Thread.sleep(SLOW_FRAME_MS); count++ }
                FileOutputStream(descriptor).apply { write(count); flush() }
            },
            downloadClient = host.client,
            idleTimeoutMs = SLOW_FRAME_MS * 2,
        )
        assertTrue(client.warmArchive("slow-damaged"))
        directory.spoolFiles().single().writeBytes(damagedAt(FRAMES - 1))

        assertTrue(client.exportToMp4(context, "slow-damaged", "title", "marker-slow-damaged").isSuccess)
        assertEquals(2, attempts)
        assertEquals(2, host.wholeRequests)
    }

    private val oversizedFrame: ByteArray by lazy {
        val bitmap = Bitmap.createBitmap(1, 9_000, Bitmap.Config.ARGB_8888)
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also { bitmap.recycle() }
    }

    private fun damagedAt(index: Int): ByteArray = zip.copyOf().also { bytes ->
        fun u16(at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
        var end = 0
        repeat(index + 1) { end += 30 + u16(end + 26) + u16(end + 28) + (u16(end + 18) or (u16(end + 20) shl 16)) }
        bytes[end - 1]++
    }

    private fun undecodableAt(index: Int): ByteArray = buildZip(
        names.mapIndexed { at, name -> ZipPart(name, if (at == index) oversizedFrame else pngFrame(colors[at])) },
    )

    private fun privateExports(): List<File> =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "TheoriaCodex").listFiles().orEmpty().toList()

    private companion object {
        const val FRAMES = 4
        const val RANDOM_PLANS = 18
        const val SEED = 996
        const val SLOW_FRAME_MS = 500L
        const val FRAME_PADDING = 48 * 1024
        const val SLOW_BYTES_PER_SECOND = 160_000L
        const val SLOW_IDLE_MS = 400L
    }
}
