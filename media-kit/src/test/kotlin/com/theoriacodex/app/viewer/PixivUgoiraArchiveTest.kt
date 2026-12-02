package com.theoriacodex.app.viewer

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PixivUgoiraArchiveTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `valid archive reports bounded compressed expanded and frame counts (ADR 0112)`() {
        val archive = zip(
            "valid.zip",
            mapOf("0001.jpg" to byteArrayOf(1, 2, 3), "0002.jpg" to byteArrayOf(4, 5)),
        )

        val stats = validateUgoiraArchive(
            archive,
            listOf(UgoiraFrameSpec("0001.jpg", 50), UgoiraFrameSpec("0002.jpg", 60)),
        )

        assertEquals(5L, stats.expandedBytes)
        assertEquals(2, stats.frameCount)
        assertEquals(archive.length(), stats.compressedBytes)
    }

    @Test
    fun `archive rejects unsafe names metadata mismatch and duplicate frame specs (ADR 0112)`() {
        val unsafe = zip("unsafe.zip", mapOf("../frame.jpg" to byteArrayOf(1)))
        val valid = zip("mismatch.zip", mapOf("frame.jpg" to byteArrayOf(1)))

        assertThrows(IOException::class.java) {
            validateUgoiraArchive(unsafe, listOf(UgoiraFrameSpec("../frame.jpg", 50)))
        }
        assertThrows(IOException::class.java) {
            validateUgoiraArchive(valid, listOf(UgoiraFrameSpec("other.jpg", 50)))
        }
        assertThrows(IOException::class.java) {
            validateUgoiraArchive(
                valid,
                listOf(UgoiraFrameSpec("frame.jpg", 50), UgoiraFrameSpec("frame.jpg", 50)),
            )
        }
    }

    @Test
    fun `archive rejects compressed frame-count and per-frame expansion limits (ADR 0112)`() {
        val oversized = temporaryFolder.newFile("oversized.zip")
        RandomAccessFile(oversized, "rw").use { file ->
            file.setLength(UGOIRA_MAX_COMPRESSED_BYTES + 1L)
        }
        val expanded = temporaryFolder.newFile("expanded.zip")
        ZipOutputStream(FileOutputStream(expanded)).use { zip ->
            zip.putNextEntry(ZipEntry("frame.jpg"))
            val block = ByteArray(64 * 1024)
            repeat((UGOIRA_MAX_FRAME_EXPANDED_BYTES / block.size).toInt() + 1) {
                zip.write(block)
            }
            zip.closeEntry()
        }

        assertThrows(IOException::class.java) {
            validateUgoiraArchive(oversized, listOf(UgoiraFrameSpec("frame.jpg", 50)))
        }
        assertThrows(IOException::class.java) {
            validateUgoiraArchive(
                zip("many.zip", List(UGOIRA_MAX_FRAME_COUNT + 1) { index -> "$index.jpg" to byteArrayOf(1) }.toMap()),
                List(UGOIRA_MAX_FRAME_COUNT + 1) { index -> UgoiraFrameSpec("$index.jpg", 50) },
            )
        }
        assertThrows(IOException::class.java) {
            validateUgoiraArchive(expanded, listOf(UgoiraFrameSpec("frame.jpg", 50)))
        }
    }

    @Test
    fun `the structure check rejects oversized frames and archives from the central directory, before inflating anything (ADR 0230)`() {
        val frame = UGOIRA_MAX_FRAME_EXPANDED_BYTES.toInt()
        val oversizedFrame = zeros("frame.zip", listOf("0001.jpg" to frame + 1))
        val frameCount = (UGOIRA_MAX_TOTAL_EXPANDED_BYTES / frame).toInt() + 1
        val names = List(frameCount) { index -> "$index.jpg" }
        val oversizedArchive = zeros("archive.zip", names.map { it to frame })

        assertThrows(IOException::class.java) {
            checkUgoiraArchiveStructure(oversizedFrame, listOf(UgoiraFrameSpec("0001.jpg", 50)))
        }
        assertThrows(IOException::class.java) {
            checkUgoiraArchiveStructure(oversizedArchive, names.map { UgoiraFrameSpec(it, 50) })
        }
    }

    @Test
    fun `only defects that prove the archive's bytes are bad are reported as damage, never a limit or a bad frame list (ADR 0239)`() {
        val frame = listOf(UgoiraFrameSpec("frame.jpg", 50))
        val valid = zip("listed.zip", mapOf("frame.jpg" to byteArrayOf(1)))
        val damaged = mapOf(
            "empty" to (temporaryFolder.newFile("empty.zip") to frame),
            "not a zip" to (temporaryFolder.newFile("page.zip").apply { writeText("<html></html>") } to frame),
            "unsafe entry" to (zip("entry.zip", mapOf("../frame.jpg" to byteArrayOf(1))) to frame),
            "unlisted entry" to (zip("extra.zip", mapOf("frame.jpg" to byteArrayOf(1), "other.jpg" to byteArrayOf(2))) to frame),
            "missing entry" to (valid to frame + UgoiraFrameSpec("other.jpg", 50)),
        )
        val oversized = temporaryFolder.newFile("large.zip").also { file -> RandomAccessFile(file, "rw").use { it.setLength(UGOIRA_MAX_COMPRESSED_BYTES + 1L) } }
        val limited = mapOf(
            "compressed limit" to (oversized to frame),
            "expanded limit" to (zeros("wide.zip", listOf("frame.jpg" to UGOIRA_MAX_FRAME_EXPANDED_BYTES.toInt() + 1)) to frame),
            "frame list" to (valid to frame + frame),
        )

        damaged.forEach { (name, case) ->
            listOf(::checkUgoiraArchiveStructure, ::validateArchive).forEach { check ->
                val failure = runCatching { check(case.first, case.second) }.exceptionOrNull()
                assertTrue("$name: $failure", failure is UgoiraArchiveDamaged)
            }
        }
        limited.forEach { (name, case) ->
            listOf(::checkUgoiraArchiveStructure, ::validateArchive).forEach { check ->
                val failure = runCatching { check(case.first, case.second) }.exceptionOrNull()
                assertTrue("$name: $failure", failure is IOException && failure !is UgoiraArchiveDamaged)
            }
        }
    }

    @Test
    fun `a listed entry that cannot be inflated, ends early or fails its checksum is damage when read from the complete file (ADR 0239)`() {
        val content = ByteArray(4_096) { (it % 7).toByte() }
        val intact = buildZip(listOf(ZipPart("frame.jpg", content)), ZipLayout.SIZED_DEFLATED)
        val stored = buildZip(listOf(ZipPart("frame.jpg", content)), ZipLayout.SIZED_STORED)
        val dataStart = 30 + "frame.jpg".length
        val cases = mapOf(
            "inflation" to intact.copyOf().also { it[dataStart] = 0x07 },
            "checksum" to stored.copyOf().also { it[dataStart] = (it[dataStart] + 1).toByte() },
            "early end" to intact.copyOf().also { bytes ->
                val directory = (0..bytes.size - 4).last { offset -> bytes[offset] == 0x50.toByte() && bytes[offset + 1] == 0x4B.toByte() && bytes[offset + 2] == 0x01.toByte() && bytes[offset + 3] == 0x02.toByte() }
                bytes[directory + CENTRAL_COMPRESSED_SIZE_OFFSET] = (bytes[directory + CENTRAL_COMPRESSED_SIZE_OFFSET] - EARLY_END_BYTES).toByte()
            },
        )

        cases.forEach { (name, bytes) ->
            val file = temporaryFolder.newFile("$name.zip").apply { writeBytes(bytes) }
            val failure = ZipFileUgoiraFrames(file, verify = true).use { frames ->
                runCatching { runBlocking { frames.frame(UgoiraFrameSpec("frame.jpg", 50)) } }.exceptionOrNull()
            }
            assertTrue("$name: $failure", failure is UgoiraArchiveDamaged)
        }
    }

    private fun validateArchive(archive: File, specs: List<UgoiraFrameSpec>) {
        validateUgoiraArchive(archive, specs)
    }

    private fun zeros(name: String, entries: List<Pair<String, Int>>): File {
        val file = temporaryFolder.newFile(name)
        val block = ByteArray(1 shl 20)
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (entryName, size) ->
                zip.putNextEntry(ZipEntry(entryName))
                var remaining = size
                while (remaining > 0) {
                    val count = minOf(remaining, block.size)
                    zip.write(block, 0, count)
                    remaining -= count
                }
                zip.closeEntry()
            }
        }
        return file
    }

    private fun zip(name: String, entries: Map<String, ByteArray>): File {
        val file = temporaryFolder.newFile(name)
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (entryName, bytes) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }
}

private const val CENTRAL_COMPRESSED_SIZE_OFFSET = 20
private const val EARLY_END_BYTES = 8
