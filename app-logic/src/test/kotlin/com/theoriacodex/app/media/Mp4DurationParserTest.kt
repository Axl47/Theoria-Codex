package com.theoriacodex.app.media

import com.theoriacodex.app.media.ContainerDurationParseResult.Known
import com.theoriacodex.app.media.ContainerDurationParseResult.Unsupported
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class Mp4DurationParserTest {
    @Test
    fun `parses version zero movie header from head window`() {
        val file = mp4File(movieHeaderVersionZero(timescale = 1_000, duration = 12_345))

        assertEquals(
            ContainerDurationParseResult.Known(12_345L),
            parseMp4Duration(listOf(window(file))),
        )
    }

    @Test
    fun `parses movie metadata contained in tail window`() {
        val head = box("ftyp", byteArrayOf(0, 0, 0, 0)) + box("mdat", ByteArray(300))
        val moov = box("moov", box("mvhd", movieHeaderVersionZero(1_000, 8_000)))
        val total = head.size + moov.size

        assertEquals(
            ContainerDurationParseResult.Known(8_000L),
            parseMp4Duration(
                listOf(
                    MediaByteWindow(head.copyOfRange(0, 64), 0L, total.toLong()),
                    MediaByteWindow(moov, head.size.toLong(), total.toLong()),
                ),
            ),
        )
    }

    @Test
    fun `next box offset skips the media data and stops at moov or for other containers (ADR 0068)`() {
        val head = ByteArray(8).also { "ftyp".encodeToByteArray().copyInto(it, destinationOffset = 4); it[3] = 8 }
        val mdat = ByteArray(8).also { "mdat".encodeToByteArray().copyInto(it, destinationOffset = 4); it[2] = 1 }
        val moov = ByteArray(8).also { "moov".encodeToByteArray().copyInto(it, destinationOffset = 4); it[3] = 8 }

        assertEquals(264L, nextMp4TopLevelBoxOffset(MediaByteWindow(head + mdat, 0L, 1_000L)))
        assertEquals(null, nextMp4TopLevelBoxOffset(MediaByteWindow(head + moov, 0L, 1_000L)))
        assertEquals(null, nextMp4TopLevelBoxOffset(MediaByteWindow(ByteArray(16), 0L, 1_000L)))
        assertEquals(8L, nextMp4TopLevelBoxOffset(MediaByteWindow(head + ByteArray(4), 0L, 1_000L)))
    }

    @Test
    fun `window cut inside the movie header requests more bytes`() {
        val file = mp4File(movieHeaderVersionZero(timescale = 1_000, duration = 8_000))
        val cut = MediaByteWindow(file.copyOf(file.size - 6), absoluteStart = 0L, totalBytes = file.size.toLong())

        assertEquals(ContainerDurationParseResult.NeedMoreData, parseMp4Duration(listOf(cut)))
    }

    @Test
    fun `box edge cases settle without inventing a duration`() {
        val real = box("mvhd", movieHeaderVersionZero(timescale = 1_000, duration = 8_000))
        val garbage = box("moov", box("mvhd", movieHeaderVersionZero(timescale = 1_000, duration = 999_000)))
        val cases = listOf(
            Case("v0 unknown duration", mp4File(movieHeaderVersionZero(1_000, -1)), missingDuration),
            Case("v1 unknown duration", mp4File(movieHeaderVersionOne(1_000, -1L)), missingDuration),
            Case(
                "mvhd too small reads into the next box",
                ftyp + box("moov", box("mvhd", ByteArray(4)) + box("free", uint(1_000) + uint(5_000))),
                malformed,
            ),
            Case("child size below its header", ftyp + box("moov", uint(4) + "free".ascii() + ByteArray(8)), malformed),
            Case("moov size zero runs to the end", ftyp + uint(0) + "moov".ascii() + real, Known(8_000L)),
            Case(
                "moov with 64-bit size",
                ftyp + uint(1) + "moov".ascii() + ulong(16L + real.size) + real,
                Known(8_000L),
            ),
            Case("mvhd version two", mp4File(movieHeaderVersionZero(1_000, 8_000).also { it[0] = 2 }), malformed),
            Case("moov past the end of the file", ftyp + uint(400) + "moov".ascii() + real, malformed),
            Case("moov bytes inside mdat", ftyp + box("mdat", garbage) + box("moov", real), Known(8_000L)),
        )

        val wrong = cases.mapNotNull { case ->
            val result = parseMp4Duration(listOf(window(case.file)))
            "${case.name}: $result".takeIf { result != case.expected }
        }

        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `missing movie header settles missing duration`() {
        val file = box("ftyp", byteArrayOf()) + box("moov", box("free", byteArrayOf()))

        assertEquals(
            ContainerDurationParseResult.Unsupported(
                ContainerDurationUnsupportedReason.MISSING_DURATION,
            ),
            parseMp4Duration(listOf(window(file))),
        )
    }

    @Test
    fun `zero timescale is malformed`() {
        val file = mp4File(movieHeaderVersionZero(timescale = 0, duration = 8_000))

        assertEquals(
            ContainerDurationParseResult.Unsupported(ContainerDurationUnsupportedReason.MALFORMED),
            parseMp4Duration(listOf(window(file))),
        )
    }

    @Test
    fun `unsigned version one duration overflow is rejected`() {
        val file = mp4File(movieHeaderVersionOne(timescale = 1, duration = Long.MAX_VALUE))

        assertEquals(
            ContainerDurationParseResult.Unsupported(ContainerDurationUnsupportedReason.OVERFLOW),
            parseMp4Duration(listOf(window(file))),
        )
    }

    private fun mp4File(movieHeader: ByteArray): ByteArray = ftyp + box("moov", box("mvhd", movieHeader))

    private fun movieHeaderVersionZero(timescale: Int, duration: Int): ByteArray {
        return ByteArray(20).apply {
            writeUInt(offset = 12, value = timescale)
            writeUInt(offset = 16, value = duration)
        }
    }

    private fun movieHeaderVersionOne(timescale: Int, duration: Long): ByteArray {
        return ByteArray(32).apply {
            this[0] = 1
            writeUInt(offset = 20, value = timescale)
            ByteBuffer.wrap(this, 24, Long.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN).putLong(duration)
        }
    }

    private fun uint(value: Int): ByteArray = ByteArray(Int.SIZE_BYTES).apply { writeUInt(offset = 0, value = value) }

    private fun ulong(value: Long): ByteArray {
        return ByteBuffer.allocate(Long.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN).putLong(value).array()
    }

    private fun String.ascii(): ByteArray = toByteArray(Charsets.US_ASCII)

    private fun ByteArray.writeUInt(offset: Int, value: Int) {
        ByteBuffer.wrap(this, offset, Int.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN).putInt(value)
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(payload.size + 8).array())
        output.write(type.toByteArray(Charsets.US_ASCII))
        output.write(payload)
        return output.toByteArray()
    }

    private fun window(bytes: ByteArray): MediaByteWindow {
        return MediaByteWindow(bytes, absoluteStart = 0L, totalBytes = bytes.size.toLong())
    }

    private class Case(val name: String, val file: ByteArray, val expected: ContainerDurationParseResult)

    private val ftyp = box("ftyp", byteArrayOf(0, 0, 0, 0))
    private val malformed = Unsupported(ContainerDurationUnsupportedReason.MALFORMED)
    private val missingDuration = Unsupported(ContainerDurationUnsupportedReason.MISSING_DURATION)
}
