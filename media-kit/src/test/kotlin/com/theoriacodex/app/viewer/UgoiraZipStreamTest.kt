package com.theoriacodex.app.viewer

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UgoiraZipStreamTest {
    private val first = ZipPart("000000.jpg", Random(1).nextBytes(700))
    private val second = ZipPart("000001.jpg", ByteArray(900) { (it % 7).toByte() })

    @Test
    fun `with sizes in its local header an entry is readable from the first prefix that holds its last byte, never one byte earlier (ADR 0239)`() {
        listOf(ZipLayout.SIZED_STORED, ZipLayout.SIZED_DEFLATED).forEach { layout ->
            val zip = buildZip(listOf(first, second), layout)
            val ends = listOf(first, second).associate { part -> part.name to dataEnd(zip, part.name) }
            (0..zip.size).forEach { prefix ->
                val index = indexOf(listOf(first, second))
                index.advance(prefix.toLong(), zip.bytes())
                listOf(first, second).forEach { part ->
                    val entry = index.entry(part.name)?.takeIf { it.dataEnd <= prefix }
                    assertEquals("$layout ${part.name} at $prefix", prefix >= ends.getValue(part.name), entry != null)
                    entry?.let { assertArrayEquals(part.bytes, it.readFrame(zip.bytes())) }
                }
                assertTrue(index.sequential)
            }
        }
    }

    @Test
    fun `an entry whose sizes sit in a trailing data descriptor stops the sequential index, so the archive waits for its central directory (ADR 0239)`() {
        val zip = buildZip(listOf(first, second), ZipLayout.DESCRIPTOR_DEFLATED)
        val index = indexOf(listOf(first, second))
        assertTrue(index.sequential)

        index.advance(zip.size.toLong(), zip.bytes())

        assertFalse(index.sequential)
        assertNull(index.entry(first.name))
    }

    @Test
    fun `entries stored in another order than the metadata are each readable once their own bytes arrive (ADR 0239)`() {
        val zip = buildZip(listOf(second, first))
        val index = indexOf(listOf(first, second))
        val secondEnd = dataEnd(zip, second.name)

        index.advance(secondEnd.toLong(), zip.bytes())
        assertNotNull(index.entry(second.name))
        assertNull(index.entry(first.name))

        index.advance(zip.size.toLong(), zip.bytes())
        assertArrayEquals(first.bytes, checkNotNull(index.entry(first.name)).readFrame(zip.bytes()))
    }

    @Test
    fun `a prefix that ends inside a header or a name waits and resumes where it stopped (ADR 0239)`() {
        val zip = buildZip(listOf(first, second))
        val index = indexOf(listOf(first, second))
        listOf(2L, 17L, 31L, 35L).forEach { prefix ->
            index.advance(prefix, zip.bytes())
            assertNull(index.entry(first.name))
            assertTrue(index.sequential)
        }
        index.advance(zip.size.toLong(), zip.bytes())
        assertNotNull(index.entry(second.name))
    }

    @Test
    fun `a frame over the per-frame limit or a running total over the archive limit is never read from the prefix, after earlier frames were readable (ADR 0239)`() {
        val oversized = ZipPart("000001.jpg", ByteArray(4), declaredSize = UGOIRA_MAX_FRAME_EXPANDED_BYTES + 1)
        val zip = buildZip(listOf(first, oversized), ZipLayout.SIZED_DEFLATED)
        val index = indexOf(listOf(first, oversized))
        index.advance(dataEnd(zip, first.name).toLong(), zip.bytes())
        assertNotNull(index.entry(first.name))
        index.advance(zip.size.toLong(), zip.bytes())
        assertFalse(index.sequential)
        assertNull(index.entry(oversized.name))

        val many = List(17) { ZipPart("%06d.jpg".format(it), ByteArray(4), declaredSize = UGOIRA_MAX_FRAME_EXPANDED_BYTES) }
        val total = buildZip(many, ZipLayout.SIZED_DEFLATED)
        val totalIndex = indexOf(many).apply { advance(total.size.toLong(), total.bytes()) }
        assertFalse(totalIndex.sequential)
        assertNotNull(totalIndex.entry(many[15].name))
        assertNull(totalIndex.entry(many[16].name))
    }

    @Test
    fun `unknown, duplicate and unsafe names stop the prefix reader, so the central directory decides (ADR 0239)`() {
        listOf(
            listOf(first, ZipPart("stray.jpg", ByteArray(3)), second),
            listOf(first, first, second),
            listOf(first, ZipPart("../000001.jpg", ByteArray(3)), second),
        ).forEach { parts ->
            val zip = buildZip(parts)
            val index = indexOf(listOf(first, second)).apply { advance(zip.size.toLong(), zip.bytes()) }
            assertFalse(index.sequential)
            assertEquals(dataEnd(zip, first.name).toLong(), checkNotNull(index.entry(first.name)).dataEnd)
            assertNull(index.entry(second.name))
        }
    }

    @Test
    fun `a corrupt, encrypted or ZIP64 header falls back to the central directory and damaged data never reads (ADR 0239)`() {
        val zip = buildZip(listOf(first, second))
        val corrupt = zip.copyOf().also { it[0] = 0 }
        val encrypted = zip.copyOf().also { it[6] = 1 }
        val zip64 = zip.copyOf().also { bytes -> (18 until 26).forEach { bytes[it] = 0xFF.toByte() } }
        listOf(corrupt, encrypted, zip64).forEach { bytes ->
            val index = indexOf(listOf(first, second))
            index.advance(bytes.size.toLong(), bytes.bytes())
            assertFalse(index.sequential)
            assertNull(index.entry(first.name))
        }

        val damaged = zip.copyOf().also { it[dataEnd(zip, first.name) - 1] = (it[dataEnd(zip, first.name) - 1] + 1).toByte() }
        val index = indexOf(listOf(first, second)).apply { advance(damaged.size.toLong(), damaged.bytes()) }
        assertThrows(UgoiraArchiveDamaged::class.java) { checkNotNull(index.entry(first.name)).readFrame(damaged.bytes()) }
    }

    @Test
    fun `a deflated frame that inflates past its declared size never reads (ADR 0239)`() {
        val lying = ZipPart(first.name, first.bytes, declaredSize = first.bytes.size - 1L)
        val zip = buildZip(listOf(lying), ZipLayout.SIZED_DEFLATED)
        val index = indexOf(listOf(first)).apply { advance(zip.size.toLong(), zip.bytes()) }

        assertThrows(UgoiraArchiveDamaged::class.java) { checkNotNull(index.entry(first.name)).readFrame(zip.bytes()) }
    }

    private fun indexOf(parts: List<ZipPart>) = UgoiraZipIndex(parts.map { UgoiraFrameSpec(it.name, 50) })

    private fun ByteArray.bytes() = UgoiraArchiveBytes { position, buffer, offset, length ->
        val count = minOf(length.toLong(), size - position).toInt()
        if (count <= 0) -1 else count.also { copyInto(buffer, offset, position.toInt(), position.toInt() + count) }
    }

    private fun dataEnd(zip: ByteArray, name: String): Int {
        var offset = 0
        while (true) {
            val nameLength = zip.u16(offset + 26)
            val entryName = zip.copyOfRange(offset + 30, offset + 30 + nameLength).decodeToString()
            val end = offset + 30 + nameLength + zip.u16(offset + 28) + zip.u32(offset + 18)
            if (entryName == name) return end
            offset = end
        }
    }

    private fun ByteArray.u16(at: Int) = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.u32(at: Int) = u16(at) or (u16(at + 2) shl 16)
}
