package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason

internal enum class GifToken { NEED_DATA, HEADER, GRAPHIC_CONTROL, LOOP, IMAGE, IMAGE_DATA, IMAGE_END, TRAILER }

internal class GifBlockWalker(private val input: GifInput) {
    private enum class State { HEADER, BLOCK, EXTENSION, IMAGE_DATA, DONE }

    private val buffer = ByteArray(BUFFER_BYTES)
    private var bufferStart = 0L
    private var bufferLength = 0
    private var available = 0L
    private var state = State.HEADER
    private var subBlockRemaining = 0
    private var extensionLabel = 0
    private var extensionBlocks = 0
    private var animationExtension = false

    var position = 0L
        private set
    var canvasWidth = 0
        private set
    var canvasHeight = 0
        private set
    val globalPalette = IntArray(PALETTE_ENTRIES)
    var hasGlobalPalette = false
        private set
    val localPalette = IntArray(PALETTE_ENTRIES)
    var hasLocalPalette = false
        private set
    var disposal = 0
        private set
    var delayCentiseconds = 0
        private set
    var delayPosition = 0L
        private set
    var imagePosition = 0L
        private set
    private var graphicControlLength = 0
    private val terminator = ByteArray(1)
    var transparentIndex = NO_TRANSPARENCY
        private set
    var loopCount = 0
        private set
    var imageLeft = 0
        private set
    var imageTop = 0
        private set
    var imageWidth = 0
        private set
    var imageHeight = 0
        private set
    var interlaced = false
        private set
    var minCodeSize = 0
        private set
    val data: ByteArray get() = buffer
    var dataOffset = 0
        private set
    var dataLength = 0
        private set

    private fun atBlockBoundary(available: Long): Boolean =
        (state == State.BLOCK && position == available) || state == State.DONE

    fun requireEndAt(available: Long, frames: Int) {
        if (frames == 0 || !atBlockBoundary(available)) {
            throw GifDecodeException(Reason.TRUNCATED, "GIF ends at byte $available inside a block")
        }
    }

    fun requireCanvas(limits: GifLimits): Long {
        if (canvasWidth == 0 || canvasHeight == 0) throw GifDecodeException(Reason.CORRUPT, "Empty ${canvasWidth}x$canvasHeight canvas")
        val pixels = canvasWidth.toLong() * canvasHeight
        if (pixels > limits.maxCanvasPixels) {
            throw GifDecodeException(Reason.LIMIT_EXCEEDED, "Canvas ${canvasWidth}x$canvasHeight exceeds ${limits.maxCanvasPixels} pixels")
        }
        return pixels
    }

    fun requireFrame(index: Int, isNew: Boolean, limits: GifLimits) {
        if (isNew && index >= limits.maxFrames) throw GifDecodeException(Reason.LIMIT_EXCEEDED, "More than ${limits.maxFrames} frames")
        if (imageWidth.toLong() * imageHeight > limits.maxCanvasPixels) {
            throw GifDecodeException(Reason.LIMIT_EXCEEDED, "Frame ${imageWidth}x$imageHeight exceeds ${limits.maxCanvasPixels} pixels")
        }
        if (!hasLocalPalette && !hasGlobalPalette) throw GifDecodeException(Reason.CORRUPT, "Frame $index has no colour table")
    }

    fun isCanonicalGraphicControl(available: Long): Boolean {
        if (graphicControlLength != GRAPHIC_CONTROL_BYTES || position >= available) return false
        val offset = position - bufferStart
        if (offset in 0 until bufferLength) return buffer[offset.toInt()] == 0.toByte()
        input.readFully(position, terminator, 0, 1)
        return terminator[0] == 0.toByte()
    }

    fun restart(at: Long) {
        position = at
        state = State.BLOCK
        subBlockRemaining = 0
    }

    fun next(available: Long): GifToken {
        this.available = available
        while (true) {
            val token = when (state) {
                State.HEADER -> readHeader()
                State.BLOCK -> readBlockStart()
                State.EXTENSION -> readExtensionBlock()
                State.IMAGE_DATA -> readImageData()
                State.DONE -> GifToken.TRAILER
            }
            if (token != null) return token
        }
    }

    private fun readHeader(): GifToken {
        if (!ensure(HEADER_BYTES)) return GifToken.NEED_DATA
        if (!hasSignature()) throw GifDecodeException(Reason.NOT_A_GIF, "Missing GIF87a or GIF89a signature")
        val packed = byteAt(10)
        val paletteBytes = paletteBytes(packed)
        if (!ensure(HEADER_BYTES + paletteBytes)) return GifToken.NEED_DATA
        canvasWidth = shortAt(6)
        canvasHeight = shortAt(8)
        hasGlobalPalette = paletteBytes > 0
        readPalette(HEADER_BYTES, paletteBytes, globalPalette)
        skip(HEADER_BYTES + paletteBytes)
        state = State.BLOCK
        return GifToken.HEADER
    }

    private fun hasSignature(): Boolean =
        SIGNATURE_PREFIX.indices.all { byteAt(it) == SIGNATURE_PREFIX[it].code } &&
            (byteAt(4) == '7'.code || byteAt(4) == '9'.code) && byteAt(5) == 'a'.code

    private fun readBlockStart(): GifToken? {
        if (!ensure(1)) return GifToken.NEED_DATA
        return when (byteAt(0)) {
            EXTENSION_INTRODUCER -> {
                if (!ensure(2)) return GifToken.NEED_DATA
                extensionLabel = byteAt(1)
                extensionBlocks = 0
                animationExtension = false
                skip(2)
                state = State.EXTENSION
                null
            }
            IMAGE_SEPARATOR -> {
                imagePosition = position
                readImageDescriptor()
            }
            TRAILER -> {
                skip(1)
                state = State.DONE
                GifToken.TRAILER
            }
            else -> throw GifDecodeException(Reason.CORRUPT, "Unknown block 0x${byteAt(0).toString(HEX)} at $position")
        }
    }

    private fun readExtensionBlock(): GifToken? {
        if (!ensure(1)) return GifToken.NEED_DATA
        val length = byteAt(0)
        if (!ensure(1 + length)) return GifToken.NEED_DATA
        if (length == 0) {
            skip(1)
            state = State.BLOCK
            return null
        }
        val token = when (extensionLabel) {
            GRAPHIC_CONTROL_LABEL -> if (extensionBlocks == 0) readGraphicControl(length) else null
            APPLICATION_LABEL -> readApplicationBlock(length)
            else -> null
        }
        skip(1 + length)
        extensionBlocks += 1
        return token
    }

    private fun readGraphicControl(length: Int): GifToken {
        if (length < GRAPHIC_CONTROL_BYTES) throw GifDecodeException(Reason.CORRUPT, "Graphic control block too short")
        val packed = byteAt(1)
        disposal = (packed shr 2) and DISPOSAL_MASK
        delayCentiseconds = shortAt(2)
        delayPosition = position + 2
        graphicControlLength = length
        transparentIndex = if (packed and 1 != 0) byteAt(4) else NO_TRANSPARENCY
        return GifToken.GRAPHIC_CONTROL
    }

    private fun readApplicationBlock(length: Int): GifToken? {
        if (extensionBlocks == 0) {
            animationExtension = length == APPLICATION_ID_BYTES && ANIMATION_IDS.any { id ->
                id.indices.all { byteAt(1 + it) == id[it].code }
            }
            return null
        }
        if (!animationExtension || length < LOOP_BLOCK_BYTES || byteAt(1) != 1) return null
        loopCount = shortAt(2)
        return GifToken.LOOP
    }

    private fun readImageDescriptor(): GifToken {
        if (!ensure(DESCRIPTOR_BYTES)) return GifToken.NEED_DATA
        val packed = byteAt(9)
        val paletteBytes = paletteBytes(packed)
        if (!ensure(DESCRIPTOR_BYTES + paletteBytes + 1)) return GifToken.NEED_DATA
        imageLeft = shortAt(1)
        imageTop = shortAt(3)
        imageWidth = shortAt(5)
        imageHeight = shortAt(7)
        interlaced = packed and INTERLACE_FLAG != 0
        hasLocalPalette = paletteBytes > 0
        readPalette(DESCRIPTOR_BYTES, paletteBytes, localPalette)
        minCodeSize = byteAt(DESCRIPTOR_BYTES + paletteBytes)
        if (minCodeSize !in MIN_CODE_SIZES) throw GifDecodeException(Reason.CORRUPT, "LZW minimum code size $minCodeSize")
        skip(DESCRIPTOR_BYTES + paletteBytes + 1)
        state = State.IMAGE_DATA
        subBlockRemaining = 0
        return GifToken.IMAGE
    }

    private fun readImageData(): GifToken {
        if (subBlockRemaining == 0) {
            if (!ensure(1)) return GifToken.NEED_DATA
            val length = byteAt(0)
            skip(1)
            if (length == 0) {
                state = State.BLOCK
                return GifToken.IMAGE_END
            }
            subBlockRemaining = length
        }
        if (!ensure(1)) return GifToken.NEED_DATA
        dataOffset = (position - bufferStart).toInt()
        dataLength = minOf(subBlockRemaining.toLong(), (bufferLength - dataOffset).toLong(), available - position).toInt()
        skip(dataLength)
        subBlockRemaining -= dataLength
        return GifToken.IMAGE_DATA
    }

    private fun paletteBytes(packed: Int): Int =
        if (packed and PALETTE_FLAG != 0) PALETTE_ENTRY_BYTES * (2 shl (packed and PALETTE_SIZE_MASK)) else 0

    private fun readPalette(offset: Int, bytes: Int, into: IntArray) {
        into.fill(OPAQUE_BLACK)
        for (entry in 0 until bytes / PALETTE_ENTRY_BYTES) {
            val base = offset + entry * PALETTE_ENTRY_BYTES
            into[entry] = OPAQUE_BLACK or (byteAt(base) shl 16) or (byteAt(base + 1) shl 8) or byteAt(base + 2)
        }
    }

    private fun ensure(count: Int): Boolean {
        if (available - position < count) return false
        val offset = position - bufferStart
        if (offset >= 0 && offset + count <= bufferLength) return true
        val wanted = minOf(buffer.size.toLong(), available - position).toInt()
        input.readFully(position, buffer, 0, wanted)
        bufferStart = position
        bufferLength = wanted
        return true
    }

    private fun byteAt(offset: Int): Int = buffer[(position - bufferStart).toInt() + offset].toInt() and BYTE_MASK

    private fun shortAt(offset: Int): Int = byteAt(offset) or (byteAt(offset + 1) shl 8)

    private fun skip(count: Int) {
        position += count
    }

    companion object {
        const val NO_TRANSPARENCY = -1
        const val PALETTE_ENTRIES = 256
        const val OPAQUE_BLACK = 0xFF000000.toInt()
        private const val BUFFER_BYTES = 64 * 1024
        private const val HEADER_BYTES = 13
        private const val DESCRIPTOR_BYTES = 10
        private const val GRAPHIC_CONTROL_BYTES = 4
        private const val APPLICATION_ID_BYTES = 11
        private const val LOOP_BLOCK_BYTES = 3
        private const val PALETTE_ENTRY_BYTES = 3
        private const val PALETTE_FLAG = 0x80
        private const val INTERLACE_FLAG = 0x40
        private const val PALETTE_SIZE_MASK = 7
        private const val DISPOSAL_MASK = 7
        private const val BYTE_MASK = 0xFF
        private const val HEX = 16
        private const val EXTENSION_INTRODUCER = 0x21
        private const val IMAGE_SEPARATOR = 0x2C
        private const val TRAILER = 0x3B
        private const val GRAPHIC_CONTROL_LABEL = 0xF9
        private const val APPLICATION_LABEL = 0xFF
        private const val SIGNATURE_PREFIX = "GIF8"
        private val MIN_CODE_SIZES = 2..8
        private val ANIMATION_IDS = listOf("NETSCAPE2.0", "ANIMEXTS1.0")
    }
}
