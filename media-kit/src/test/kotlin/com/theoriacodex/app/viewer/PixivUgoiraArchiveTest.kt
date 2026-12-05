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
    fun `the structure check rejects an archive whose declared total exceeds the limit from the central directory, before inflating anything (ADR 0230)`() {
        val atLimitCount = (UGOIRA_MAX_TOTAL_EXPANDED_BYTES / UGOIRA_MAX_FRAME_EXPANDED_BYTES).toInt()
        val atLimitNames = List(atLimitCount) { index -> "%04d.jpg".format(index + 1) }
        val atLimitArchive = declaredSizeZip("at-limit.zip", atLimitNames, UGOIRA_MAX_FRAME_EXPANDED_BYTES)
        checkUgoiraArchiveStructure(atLimitArchive, atLimitNames.map { UgoiraFrameSpec(it, 50) })

        val overLimitNames = List(atLimitCount + 1) { index -> "%04d.jpg".format(index + 1) }
        val overLimitArchive = declaredSizeZip("over-limit.zip", overLimitNames, UGOIRA_MAX_FRAME_EXPANDED_BYTES)
        assertThrows(IOException::class.java) {
            checkUgoiraArchiveStructure(overLimitArchive, overLimitNames.map { UgoiraFrameSpec(it, 50) })
        }
    }

    @Test
    fun `only defects that prove the archive's bytes are bad are reported as damage, never a limit or a bad frame list (ADR 0112, 0239)`() {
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
        val manyNames = List(UGOIRA_MAX_FRAME_COUNT + 1) { index -> "$index.jpg" }
        val limited = mapOf(
            "compressed limit" to (oversized to frame),
            "expanded limit" to (zeros("wide.zip", listOf("frame.jpg" to UGOIRA_MAX_FRAME_EXPANDED_BYTES.toInt() + 1)) to frame),
            "frame list" to (valid to frame + frame),
            "frame count" to (zip("many.zip", manyNames.associateWith { byteArrayOf(1) }) to manyNames.map { UgoiraFrameSpec(it, 50) }),
        )
        val checks = listOf<(File, List<UgoiraFrameSpec>) -> Unit>(
            ::checkUgoiraArchiveStructure,
            { archive, specs -> validateUgoiraArchive(archive, specs) },
        )

        damaged.forEach { (name, case) ->
            checks.forEach { check ->
                val failure = runCatching { check(case.first, case.second) }.exceptionOrNull()
                assertTrue("$name: $failure", failure is UgoiraArchiveDamaged)
            }
        }
        limited.forEach { (name, case) ->
            checks.forEach { check ->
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

    private fun declaredSizeZip(name: String, entryNames: List<String>, declaredSize: Long): File {
        val bytes = buildZip(entryNames.map { ZipPart(it, byteArrayOf(1)) }, ZipLayout.SIZED_STORED).copyOf()
        var offset = (0..bytes.size - 4).first { pos ->
            bytes[pos] == 0x50.toByte() &&
                bytes[pos + 1] == 0x4b.toByte() &&
                bytes[pos + 2] == 0x01.toByte() &&
                bytes[pos + 3] == 0x02.toByte()
        }
        val sizeInt = declaredSize.toInt()
        while (offset + 46 <= bytes.size &&
            bytes[offset] == 0x50.toByte() &&
            bytes[offset + 1] == 0x4b.toByte() &&
            bytes[offset + 2] == 0x01.toByte() &&
            bytes[offset + 3] == 0x02.toByte()
        ) {
            for (i in 0 until 4) {
                bytes[offset + CENTRAL_UNCOMPRESSED_SIZE_OFFSET + i] = ((sizeInt ushr (8 * i)) and 0xff).toByte()
            }
            val nameLen = (bytes[offset + 28].toInt() and 0xff) or ((bytes[offset + 29].toInt() and 0xff) shl 8)
            val extraLen = (bytes[offset + 30].toInt() and 0xff) or ((bytes[offset + 31].toInt() and 0xff) shl 8)
            val commentLen = (bytes[offset + 32].toInt() and 0xff) or ((bytes[offset + 33].toInt() and 0xff) shl 8)
            offset += 46 + nameLen + extraLen + commentLen
        }
        return temporaryFolder.newFile(name).apply { writeBytes(bytes) }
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
private const val CENTRAL_UNCOMPRESSED_SIZE_OFFSET = 24
private const val EARLY_END_BYTES = 8
