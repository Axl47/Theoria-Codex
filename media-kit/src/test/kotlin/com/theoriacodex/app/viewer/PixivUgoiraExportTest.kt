package com.theoriacodex.app.viewer

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.ExportProvider
import com.theoriacodex.app.media.spool.ScriptedMediaHost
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
    private val damaged = zip.copyOf().also { it[firstFrameEnd(zip).toInt() - 1]++ }
    private lateinit var context: Context
    private lateinit var provider: ExportProvider

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = ExportProvider(temp.newFolder())
        provider.attachInfo(context, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
    }

    private enum class Moment { NONE, CANCEL, FAIL_ONCE, FAIL, CLEAR, DAMAGED_CACHE, DAMAGED_DOWNLOAD }

    @Test
    fun `an export cancelled, failed or cleared at any frame publishes all of it or nothing and keeps a good archive (ADR 0300)`() = runIo {
        val random = Random(SEED)
        val plans = Moment.entries.map { it to 0 } + List(RANDOM_PLANS) { Moment.entries.random(random) to random.nextInt(FRAMES) }
        plans.forEachIndexed { round, (moment, at) ->
            val label = "round $round: $moment at frame $at"
            val host = ScriptedMediaHost(if (moment == Moment.DAMAGED_DOWNLOAD) damaged else zip)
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
                frames.forEachIndexed { index, frame ->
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
                        Moment.NONE, Moment.DAMAGED_CACHE, Moment.DAMAGED_DOWNLOAD -> Unit
                    }
                    checkActive()
                    seen += frame.bitmap.getPixel(0, 0)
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
                directory.spoolFiles().single().writeBytes(damaged)
            }

            val export = async(start = CoroutineStart.LAZY) { subject.exportToMp4(context, "$round", "title", "marker-$round") }
            cancel = { export.cancel() }
            export.join()

            when (moment) {
                Moment.CANCEL -> assertTrue(label, export.isCancelled)
                Moment.FAIL -> assertEquals(label, "encoder failed", export.await().exceptionOrNull()?.message)
                Moment.DAMAGED_DOWNLOAD -> assertTrue(label, export.await().exceptionOrNull() is UgoiraArchiveDamaged)
                else -> {
                    val uri = export.await().getOrThrow()
                    assertEquals(label, colors, seen)
                    assertEquals(label, FRAMES, context.contentResolver.openInputStream(uri)?.use { it.read() })
                }
            }
            val published = moment !in listOf(Moment.CANCEL, Moment.FAIL, Moment.DAMAGED_DOWNLOAD)
            assertEquals(label, if (published && moment != Moment.FAIL_ONCE) 1 else 0, provider.rowCount)
            assertEquals(label, if (moment == Moment.FAIL_ONCE) 1 else 0, privateExports().size)
            val encodes = when (moment) {
                Moment.DAMAGED_DOWNLOAD -> 0
                Moment.FAIL_ONCE, Moment.FAIL -> 2
                else -> 1
            }
            assertEquals(label, encodes, attempts)
            assertEquals(label, if (moment == Moment.DAMAGED_CACHE) 2 else 1, host.wholeRequests)
            val kept = directory.spoolFiles().map { it.readBytes() }
            if (moment == Moment.DAMAGED_DOWNLOAD) {
                assertEquals(label, 0, kept.size)
            } else {
                assertTrue(label, zip.contentEquals(kept.single()))
            }

            provider.clear()
            privateExports().forEach(File::delete)
        }
    }

    @Test
    fun `a damaged saved copy fails its export without a request and is left as it is (ADR 0300)`() = runIo {
        val offline = File(temp.newFolder(), "saved.zip").apply { writeBytes(damaged) }
        writeUgoiraFrameMetadata(offline, names.map { UgoiraFrameSpec(it, delayMs = 50) })
        val host = ScriptedMediaHost(zip)
        val client = temp.fixtureClient(host = host, offlineArchiveLookup = { offline })

        val failure = client.exportToMp4(context, "saved", "title", "marker-saved").exceptionOrNull()

        assertTrue(failure is UgoiraArchiveDamaged)
        assertEquals(0, host.requests.size)
        assertEquals(0, provider.rowCount)
        assertEquals(emptyList<File>(), privateExports())
        assertTrue(damaged.contentEquals(offline.readBytes()))
    }

    private fun privateExports(): List<File> =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "TheoriaCodex").listFiles().orEmpty().toList()

    private companion object {
        const val FRAMES = 4
        const val RANDOM_PLANS = 18
        const val SEED = 996
    }
}
