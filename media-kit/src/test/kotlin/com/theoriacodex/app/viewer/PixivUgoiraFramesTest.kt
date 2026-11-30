package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PixivUgoiraFramesTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the tagger's sample spreads frames through the animation and decodes them no smaller than asked (ADR 0107)`() = runTest {
        val archive = temporaryFolder.newFile("sample.zip")
        val specs = List(12) { UgoiraFrameSpec("$it.png", 50) }
        ZipOutputStream(FileOutputStream(archive)).use { zip ->
            specs.forEachIndexed { index, spec ->
                val bitmap = Bitmap.createBitmap(64 + index, 64, Bitmap.Config.ARGB_8888)
                zip.putNextEntry(ZipEntry(spec.fileName))
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }

        assertEquals(listOf(65, 67, 69, 71, 73, 75), sampleUgoiraFrames(archive, specs, count = 6, sizePx = 64).map { it.width })
        assertEquals(listOf(16, 16), sampleUgoiraFrames(archive, specs, count = 2, sizePx = 16).map { it.height })
    }

    @Test
    fun `a cached archive evicted between its lookup and the read gives no sample instead of a failure, so sampling downloads it within its budget (ADR 0107)`() = runTest {
        val evicted = File(temporaryFolder.root, "evicted.zip")
        assertFalse(evicted.exists())

        assertNull(sampleCachedUgoiraArchive(evicted, listOf(UgoiraFrameSpec("0.png", 50)), count = 1, sizePx = 16))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a cached archive replaced or deleted after sampling opened it samples only the version it opened (ADR 0107)`() = runTest {
        val specs = List(2) { UgoiraFrameSpec("$it.png", 50) }
        fun writeArchive(file: File, widthPx: Int) = ZipOutputStream(FileOutputStream(file)).use { zip ->
            specs.forEach { spec ->
                zip.putNextEntry(ZipEntry(spec.fileName))
                Bitmap.createBitmap(widthPx, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
        val cached = temporaryFolder.newFile("cached.zip").also { writeArchive(it, widthPx = OPENED_WIDTH_PX) }
        val replacement = temporaryFolder.newFile("replacement.zip").also { writeArchive(it, widthPx = REPLACED_WIDTH_PX) }

        ZipFile(cached).use { opened ->
            assertTrue(replacement.renameTo(cached))
            assertEquals(List(2) { OPENED_WIDTH_PX }, sampleUgoiraFrames(opened, specs, count = 2, sizePx = 8).map { it.width })
            assertTrue(cached.delete())
            assertEquals(List(2) { OPENED_WIDTH_PX }, sampleUgoiraFrames(opened, specs, count = 2, sizePx = 8).map { it.width })
        }
    }

    @Test
    fun `a frame held longer is sampled once per stretch of time it fills (ADR 0107)`() {
        val held = listOf(UgoiraFrameSpec("0.png", 3_000)) + List(3) { UgoiraFrameSpec("${it + 1}.png", 1_000) }
        assertEquals(listOf(0, 0, 0, 1, 2, 3), ugoiraSampleIndices(held, count = 6))

        val pause = listOf(UgoiraFrameSpec("0.png", 60_000)) + List(11) { UgoiraFrameSpec("${it + 1}.png", 16) }
        assertEquals(List(6) { 0 }, ugoiraSampleIndices(pause, count = 6))
    }

    @Test
    fun `a frame held longer is returned once for each stretch it fills (ADR 0107)`() = runTest {
        val archive = temporaryFolder.newFile("held.zip")
        val specs = listOf(UgoiraFrameSpec("0.png", 3_000)) + List(3) { UgoiraFrameSpec("${it + 1}.png", 1_000) }
        ZipOutputStream(FileOutputStream(archive)).use { zip ->
            specs.forEach { spec ->
                zip.putNextEntry(ZipEntry(spec.fileName))
                Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }

        assertEquals(6, sampleUgoiraFrames(archive, specs, count = 6, sizePx = 4).size)
    }

    @Test
    fun `a sidecar that cannot be written leaves the archive without timing or a temporary file (ADR 0112)`() {
        val folder = temporaryFolder.newFolder()
        val archive = java.io.File(folder, "blocked.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        ugoiraMetadataFile(archive).apply { mkdirs(); resolve("occupied").writeText("x") }

        writeUgoiraFrameMetadata(archive, listOf(UgoiraFrameSpec("frame.jpg", 50)))

        assertNull(readUgoiraFrameMetadata(archive))
        assertEquals(setOf("blocked.zip", "blocked.zip.json"), folder.list().orEmpty().toSet())
    }

    @Test
    fun `a frame without delay still counts one millisecond of playing time (ADR 0107)`() {
        val instant = List(3) { UgoiraFrameSpec("$it.png", 0) } + UgoiraFrameSpec("3.png", 1)
        assertEquals(listOf(0, 1, 2, 3), ugoiraSampleIndices(instant, count = 4))
    }

    @Test
    fun `decoder publishes the first frame immediately and reuses it for complete playback (ADR 0112)`() = runTest {
        val archive = temporaryFolder.newFile("frames.zip")
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val specs = List(12) { UgoiraFrameSpec("$it.png", 50) }
        ZipOutputStream(FileOutputStream(archive)).use { zip ->
            specs.forEach { spec ->
                zip.putNextEntry(ZipEntry(spec.fileName)); zip.write(bytes); zip.closeEntry()
            }
        }
        validateUgoiraArchive(archive, specs)
        val batches = mutableListOf<UgoiraPlayback>()
        val complete = ZipFileUgoiraFrames(archive).use { source ->
            decodeUgoiraFrames(source, specs, UgoiraSizeBucket.CARD) { batches += it }
        }
        assertEquals(listOf(1, 8), batches.map { it.frames.size })
        assertEquals(12, batches.first().frameDelaysMs.size)
        assertFalse(batches.first().isComplete)
        assertTrue(complete.isComplete)
        assertEquals(12, complete.frames.size)
        assertEquals(8, batches.first().frames.first().bitmap.width)
        assertFalse(batches.first().frames.first().bitmap.isRecycled)
        assertSame(batches.first().frames.first().bitmap, complete.frames.first().bitmap)
    }

    @Test
    fun `long animations fit decoded budgets while exports keep original resolution`() {
        for (bucket in listOf(UgoiraSizeBucket.CARD, UgoiraSizeBucket.VIEWER)) {
            val sample = ugoiraFrameSampleSize(1200, 1200, 400, bucket)
            val dimension = (1200 + sample - 1) / sample
            assertTrue(dimension.toLong() * dimension * 4 * 400 <= ugoiraPlaybackBudget(bucket))
        }
        assertEquals(1, ugoiraFrameSampleSize(1200, 1200, 400, UgoiraSizeBucket.EXPORT))
    }

    @Test
    fun `disk metadata rejects damaged or replaced cache pairs (ADR 0112)`() {
        val archive = temporaryFolder.newFile("cached.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val specs = listOf(UgoiraFrameSpec("frame.jpg", 50))
        writeUgoiraFrameMetadata(archive, specs)
        assertEquals(specs, readUgoiraFrameMetadata(archive))
        val modified = archive.lastModified()
        archive.writeBytes(byteArrayOf(1, 2, 3, 4))
        archive.setLastModified(modified)
        assertNull(readUgoiraFrameMetadata(archive))

        archive.writeBytes(byteArrayOf(1, 2, 3))
        writeUgoiraFrameMetadata(archive, specs)
        archive.setLastModified(archive.lastModified() + 2_000L)
        assertNull(readUgoiraFrameMetadata(archive))

        writeUgoiraFrameMetadata(archive, specs)
        ugoiraMetadataFile(archive).writeText("broken")
        assertNull(readUgoiraFrameMetadata(archive))
    }

    @Test
    fun `the timing sidecar stores only frame timing and the archive's size and time (ADR 0112)`() {
        val archive = temporaryFolder.newFile("stored.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        writeUgoiraFrameMetadata(archive, listOf(UgoiraFrameSpec("frame.jpg", 50)))

        val stored = Json.parseToJsonElement(ugoiraMetadataFile(archive).readText()).jsonObject
        assertEquals(setOf("version", "archiveBytes", "archiveModifiedMs", "frames"), stored.keys)
        assertEquals(listOf(setOf("file", "delay")), stored.getValue("frames").jsonArray.map { it.jsonObject.keys })
    }

    @Test
    fun `disk metadata the Gson writer stored still matches its archive (ADR 0112)`() {
        val archive = temporaryFolder.newFile("ugoira-123.zip").apply {
            writeBytes(ByteArray(64) { it.toByte() })
            setLastModified(1_700_000_000_000L)
        }
        ugoiraMetadataFile(archive).writeText(
            checkNotNull(javaClass.getResource("/golden/ugoira-cache/gson-written.json")).readText(),
        )
        assertEquals(
            listOf(UgoiraFrameSpec("000000.jpg", 80), UgoiraFrameSpec("000001 & <b>.jpg", 16)),
            readUgoiraFrameMetadata(archive),
        )
    }

    private companion object {
        const val OPENED_WIDTH_PX = 8
        const val REPLACED_WIDTH_PX = 12
    }
}
