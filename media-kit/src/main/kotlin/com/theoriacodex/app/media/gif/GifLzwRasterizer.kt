package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason

internal class GifLzwRasterizer {
    private val prefix = ShortArray(MAX_CODES)
    private val suffix = ByteArray(MAX_CODES)
    private val stack = ByteArray(MAX_CODES + 1)

    private var canvas = IntArray(0)
    private var canvasWidth = 0
    private var canvasHeight = 0
    private var palette = IntArray(0)
    private var transparentIndex = GifBlockWalker.NO_TRANSPARENCY
    private var frameLeft = 0
    private var frameTop = 0
    private var frameWidth = 0
    private var frameHeight = 0
    private var visibleWidth = 0
    private var interlaced = false
    private var pass = 0
    private var row = 0
    private var rowBase = -1
    private var column = 0
    private var pixelsLeft = 0L

    private var clearCode = 0
    private var endCode = 0
    private var minCodeSize = 0
    private var codeSize = 0
    private var codeMask = 0
    private var nextCode = 0
    private var oldCode = NO_CODE
    private var first = 0
    private var datum = 0
    private var bits = 0
    private var finished = false

    fun begin(target: IntArray, width: Int, height: Int, walker: GifBlockWalker, colors: IntArray, transparent: Int) {
        canvas = target
        canvasWidth = width
        canvasHeight = height
        palette = colors
        transparentIndex = transparent
        frameLeft = walker.imageLeft
        frameTop = walker.imageTop
        frameWidth = walker.imageWidth
        frameHeight = walker.imageHeight
        visibleWidth = (canvasWidth - frameLeft).coerceIn(0, frameWidth)
        interlaced = walker.interlaced
        pass = 0
        row = 0
        column = 0
        pixelsLeft = frameWidth.toLong() * frameHeight
        updateRowBase()
        minCodeSize = walker.minCodeSize
        clearCode = 1 shl minCodeSize
        endCode = clearCode + 1
        resetTable()
        datum = 0
        bits = 0
        finished = pixelsLeft == 0L
    }

    fun decode(data: ByteArray, offset: Int, length: Int) {
        var index = offset
        val end = offset + length
        while (index < end && !finished) {
            datum = datum or ((data[index].toInt() and BYTE_MASK) shl bits)
            bits += BITS_PER_BYTE
            index += 1
            while (bits >= codeSize && !finished) {
                val code = datum and codeMask
                datum = datum ushr codeSize
                bits -= codeSize
                accept(code)
            }
        }
    }

    private fun accept(code: Int) {
        when {
            code == clearCode -> resetTable()
            code == endCode -> finished = true
            oldCode == NO_CODE -> acceptFirst(code)
            else -> acceptString(code)
        }
    }

    private fun acceptFirst(code: Int) {
        if (code > clearCode) throw GifDecodeException(Reason.CORRUPT, "LZW stream starts with code $code")
        oldCode = code
        first = code
        stack[0] = code.toByte()
        emit(1)
    }

    private fun acceptString(code: Int) {
        if (code > nextCode) throw GifDecodeException(Reason.CORRUPT, "LZW code $code beyond table end $nextCode")
        var top = 0
        var current = code
        if (code == nextCode) {
            stack[top++] = first.toByte()
            current = oldCode
        }
        while (current > endCode) {
            stack[top++] = suffix[current]
            current = prefix[current].toInt()
        }
        first = current
        stack[top++] = current.toByte()
        if (nextCode < MAX_CODES) {
            prefix[nextCode] = oldCode.toShort()
            suffix[nextCode] = current.toByte()
            nextCode += 1
            if (nextCode == codeMask + 1 && codeSize < MAX_CODE_SIZE) {
                codeSize += 1
                codeMask = (1 shl codeSize) - 1
            }
        }
        oldCode = code
        emit(top)
    }

    private fun emit(count: Int) {
        var top = count
        while (top > 0 && pixelsLeft > 0) {
            val color = stack[--top].toInt() and BYTE_MASK
            if (rowBase >= 0 && column < visibleWidth && color != transparentIndex) {
                canvas[rowBase + column] = palette[color]
            }
            pixelsLeft -= 1
            column += 1
            if (column == frameWidth) {
                column = 0
                nextRow()
            }
        }
        if (pixelsLeft == 0L) finished = true
    }

    private fun nextRow() {
        if (interlaced) {
            row += INTERLACE_STEPS[pass]
            while (row >= frameHeight && pass < INTERLACE_STARTS.lastIndex) {
                pass += 1
                row = INTERLACE_STARTS[pass]
            }
        } else {
            row += 1
        }
        updateRowBase()
    }

    private fun updateRowBase() {
        val y = frameTop + row
        rowBase = if (row < frameHeight && y < canvasHeight) y * canvasWidth + frameLeft else -1
    }

    private fun resetTable() {
        codeSize = minCodeSize + 1
        codeMask = (1 shl codeSize) - 1
        nextCode = endCode + 1
        oldCode = NO_CODE
    }

    private companion object {
        const val MAX_CODES = 4096
        const val MAX_CODE_SIZE = 12
        const val NO_CODE = -1
        const val BYTE_MASK = 0xFF
        const val BITS_PER_BYTE = 8
        val INTERLACE_STARTS = intArrayOf(0, 4, 2, 1)
        val INTERLACE_STEPS = intArrayOf(8, 8, 4, 2)
    }
}
