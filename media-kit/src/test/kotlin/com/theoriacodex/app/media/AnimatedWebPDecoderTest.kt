package com.theoriacodex.app.media

import java.io.IOException
import java.nio.ByteBuffer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnimatedWebPDecoderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `animated webp header reads the VP8X feature byte`() {
        val animated = extendedWebPHeader(featureFlags = 0x02, width = 1080, height = 1920)
        val static = extendedWebPHeader(featureFlags = 0x00)

        assertTrue(isAnimatedWebPHeader(animated))
        assertEquals(AnimatedWebPHeader(width = 1080, height = 1920), parseAnimatedWebPHeader(animated))
        assertFalse(isAnimatedWebPHeader(static))
    }

    @Test
    fun `animated webp header rejects truncated or unrelated data`() {
        assertFalse(isAnimatedWebPHeader(ByteArray(29)))
        assertFalse(isAnimatedWebPHeader("not a webp payload".toByteArray()))
        assertFalse(
            isAnimatedWebPHeader(
                extendedWebPHeader(featureFlags = 0x02).apply {
                    writeAscii(offset = 12, value = "VP8 ")
                },
            ),
        )
    }

    @Test
    fun `decoded canvas accepts gallery dimensions and rejects oversized frames`() {
        validateAnimatedWebPCanvas(AnimatedWebPHeader(width = 1080, height = 1920))

        assertThrows(IOException::class.java) {
            validateAnimatedWebPCanvas(AnimatedWebPHeader(width = 4097, height = 4097))
        }
    }

    @Test
    fun `decoder input is mapped from its file off the heap, up to the limit and not one byte more (ADR 0230)`() {
        val atLimit = temporaryFolder.newFile("limit.webp").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val overLimit = temporaryFolder.newFile("over.webp").apply { writeBytes(ByteArray(5)) }

        val mapped = mapAnimatedWebPFile(atLimit, maxBytes = 4L)

        assertTrue(mapped.isDirect)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), ByteArray(4).also { mapped.duplicate().get(it) })
        assertThrows(IOException::class.java) { mapAnimatedWebPFile(overLimit, maxBytes = 4L) }
    }

    @Test
    fun `a streamed source is spooled up to the limit and its temporary file never outlives the mapping (ADR 0230)`() {
        val directory = temporaryFolder.newFolder("spool")

        val mapped = mapSpooledAnimatedWebP(Buffer().write(byteArrayOf(1, 2, 3, 4)), directory, maxBytes = 4L)

        assertArrayEquals(byteArrayOf(1, 2, 3, 4), ByteArray(4).also { mapped.duplicate().get(it) })
        assertThrows(IOException::class.java) { mapSpooledAnimatedWebP(Buffer().write(ByteArray(5)), directory, maxBytes = 4L) }
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `byte buffer loader returns independent read only views`() {
        val loader = animatedWebPByteBufferLoader(ByteBuffer.wrap(byteArrayOf(1, 2, 3)))

        val first = loader.byteBuffer
        val second = loader.byteBuffer
        first.get()

        assertNotSame(first, second)
        assertTrue(first.isReadOnly)
        assertTrue(second.isReadOnly)
        assertTrue(first.position() == 1)
        assertTrue(second.position() == 0)
    }

    private fun extendedWebPHeader(
        featureFlags: Int,
        width: Int = 2,
        height: Int = 2,
    ): ByteArray {
        return ByteArray(30).apply {
            writeAscii(offset = 0, value = "RIFF")
            writeAscii(offset = 8, value = "WEBP")
            writeAscii(offset = 12, value = "VP8X")
            this[16] = 10
            this[20] = featureFlags.toByte()
            writeUnsignedInt24LittleEndian(offset = 24, value = width - 1)
            writeUnsignedInt24LittleEndian(offset = 27, value = height - 1)
        }
    }

    private fun ByteArray.writeAscii(offset: Int, value: String) {
        value.forEachIndexed { index, character ->
            this[offset + index] = character.code.toByte()
        }
    }

    private fun ByteArray.writeUnsignedInt24LittleEndian(offset: Int, value: Int) {
        this[offset] = value.toByte()
        this[offset + 1] = (value ushr 8).toByte()
        this[offset + 2] = (value ushr 16).toByte()
    }
}
