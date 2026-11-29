package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason

internal class KotlinGifDecoder(input: GifInput, private val limits: GifLimits) : StreamingGifDecoder {
    private class Snapshot(val frame: Int, val position: Long, val pixels: IntArray)

    private class Region(var left: Int = 0, var top: Int = 0, var right: Int = 0, var bottom: Int = 0)

    private val walker = GifBlockWalker(input)
    private val rasterizer = GifLzwRasterizer()
    private var canvas = IntArray(0)
    private var previous: IntArray? = null
    private var delays = IntArray(INITIAL_FRAME_SLOTS)
    private val snapshots = ArrayList<Snapshot>()
    private val spareSnapshots = ArrayDeque<IntArray>()
    private var snapshotCapacity = 0
    private var snapshotInterval = 1
    private var firstBoundary = NOT_STARTED
    private var boundary = NOT_STARTED
    private var frameIndex = 0
    private var emitFrom = 0
    private var disposal = DISPOSE_NONE
    private var delayCentiseconds = 0
    private var transparentIndex = GifBlockWalker.NO_TRANSPARENCY
    private var pendingDisposal = DISPOSE_NONE
    private val frameRegion = Region()
    private val pendingRegion = Region()

    override var width = 0
        private set
    override var height = 0
        private set
    override var loopCount: Int? = null
        private set
    override var frameCount = 0
        private set
    override var allFramesKnown = false
        private set

    override fun frameDelayMs(index: Int): Int {
        require(index in 0 until frameCount) { "Frame $index is not decoded yet" }
        return delays[index]
    }

    override fun advance(available: Long, inputComplete: Boolean): GifStep {
        while (true) {
            val step = when (walker.next(available)) {
                GifToken.NEED_DATA -> if (inputComplete) endOfInput(available) else GifStep.NeedMoreData
                GifToken.HEADER -> startCanvas()
                GifToken.GRAPHIC_CONTROL -> readGraphicControl()
                GifToken.LOOP -> loopCount = walker.loopCount
                GifToken.IMAGE -> beginFrame()
                GifToken.IMAGE_DATA -> rasterizer.decode(walker.data, walker.dataOffset, walker.dataLength)
                GifToken.IMAGE_END -> endFrame()
                GifToken.TRAILER -> finish()
            }
            if (step is GifStep) return step
        }
    }

    override fun copyPixels(into: IntArray) {
        require(into.size >= canvas.size) { "Pixel buffer holds ${into.size} of ${canvas.size} pixels" }
        canvas.copyInto(into)
    }

    override fun seek(frameIndex: Int) {
        require(frameIndex == 0 || frameIndex < frameCount) { "Frame $frameIndex is not decoded yet" }
        if (firstBoundary == NOT_STARTED) return
        val snapshot = snapshots.lastOrNull { it.frame <= frameIndex }
        if (snapshot == null) {
            canvas.fill(TRANSPARENT)
            restartAt(0, firstBoundary)
        } else {
            snapshot.pixels.copyInto(canvas)
            restartAt(snapshot.frame, snapshot.position)
        }
        emitFrom = frameIndex
    }

    private fun restartAt(frame: Int, position: Long) {
        walker.restart(position)
        boundary = position
        this.frameIndex = frame
        pendingDisposal = DISPOSE_NONE
        resetGraphicControl()
    }

    private fun startCanvas() {
        width = walker.canvasWidth
        height = walker.canvasHeight
        if (width == 0 || height == 0) throw GifDecodeException(Reason.CORRUPT, "Empty ${width}x$height canvas")
        val pixels = width.toLong() * height
        if (pixels > limits.maxCanvasPixels) {
            throw GifDecodeException(Reason.LIMIT_EXCEEDED, "Canvas ${width}x$height exceeds ${limits.maxCanvasPixels} pixels")
        }
        canvas = IntArray(pixels.toInt())
        snapshotCapacity = (limits.maxSnapshotBytes / (pixels * Int.SIZE_BYTES)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        firstBoundary = walker.position
        boundary = firstBoundary
    }

    private fun readGraphicControl() {
        disposal = walker.disposal
        delayCentiseconds = walker.delayCentiseconds
        transparentIndex = walker.transparentIndex
    }

    private fun resetGraphicControl() {
        disposal = DISPOSE_NONE
        delayCentiseconds = 0
        transparentIndex = GifBlockWalker.NO_TRANSPARENCY
    }

    private fun beginFrame() {
        val isNew = frameIndex == frameCount
        checkFrameLimits(isNew)
        applyPendingDisposal()
        if (isNew) takeSnapshot()
        val palette = when {
            walker.hasLocalPalette -> walker.localPalette
            walker.hasGlobalPalette -> walker.globalPalette
            else -> throw GifDecodeException(Reason.CORRUPT, "Frame $frameIndex has no colour table")
        }
        frameRegion.left = walker.imageLeft.coerceAtMost(width)
        frameRegion.top = walker.imageTop.coerceAtMost(height)
        frameRegion.right = (walker.imageLeft + walker.imageWidth).coerceAtMost(width)
        frameRegion.bottom = (walker.imageTop + walker.imageHeight).coerceAtMost(height)
        if (disposal == DISPOSE_PREVIOUS) {
            val backup = previous ?: IntArray(canvas.size).also { previous = it }
            copyRegion(canvas, backup, frameRegion)
        }
        rasterizer.begin(canvas, width, height, walker, palette, transparentIndex)
    }

    private fun checkFrameLimits(isNew: Boolean) {
        if (isNew && frameCount >= limits.maxFrames) {
            throw GifDecodeException(Reason.LIMIT_EXCEEDED, "More than ${limits.maxFrames} frames")
        }
        if (walker.imageWidth.toLong() * walker.imageHeight > limits.maxCanvasPixels) {
            throw GifDecodeException(Reason.LIMIT_EXCEEDED, "Frame ${walker.imageWidth}x${walker.imageHeight} exceeds ${limits.maxCanvasPixels} pixels")
        }
    }

    private fun endFrame(): GifStep? {
        val index = frameIndex
        if (index == frameCount) recordDelay(index)
        pendingDisposal = disposal
        pendingRegion.left = frameRegion.left
        pendingRegion.top = frameRegion.top
        pendingRegion.right = frameRegion.right
        pendingRegion.bottom = frameRegion.bottom
        resetGraphicControl()
        boundary = walker.position
        frameIndex += 1
        return if (index >= emitFrom) GifStep.Frame(index, delays[index]) else null
    }

    private fun recordDelay(index: Int) {
        if (index == delays.size) delays = delays.copyOf((delays.size * 2).coerceAtMost(limits.maxFrames))
        val delayMs = delayCentiseconds * MS_PER_CENTISECOND
        delays[index] = if (delayMs <= MIN_HONOURED_DELAY_MS) CLAMPED_DELAY_MS else delayMs
        frameCount += 1
    }

    private fun applyPendingDisposal() {
        when (pendingDisposal) {
            DISPOSE_BACKGROUND -> for (y in pendingRegion.top until pendingRegion.bottom) {
                canvas.fill(TRANSPARENT, y * width + pendingRegion.left, y * width + pendingRegion.right)
            }
            DISPOSE_PREVIOUS -> previous?.let { copyRegion(it, canvas, pendingRegion) }
        }
        pendingDisposal = DISPOSE_NONE
    }

    private fun copyRegion(from: IntArray, to: IntArray, region: Region) {
        for (y in region.top until region.bottom) {
            from.copyInto(to, y * width + region.left, y * width + region.left, y * width + region.right)
        }
    }

    private fun takeSnapshot() {
        if (frameIndex == 0 || snapshotCapacity == 0 || frameIndex % snapshotInterval != 0) return
        if (snapshots.lastOrNull()?.frame == frameIndex) return
        if (snapshots.size == snapshotCapacity) {
            snapshotInterval *= 2
            snapshots.removeAll { snapshot ->
                (snapshot.frame % snapshotInterval != 0).also { dropped -> if (dropped) spareSnapshots.addLast(snapshot.pixels) }
            }
            if (frameIndex % snapshotInterval != 0) return
        }
        val pixels = spareSnapshots.removeFirstOrNull() ?: IntArray(canvas.size)
        canvas.copyInto(pixels)
        snapshots += Snapshot(frameIndex, boundary, pixels)
    }

    private fun endOfInput(available: Long): GifStep {
        if (frameCount > 0 && walker.atBlockBoundary(available)) return finish()
        throw GifDecodeException(Reason.TRUNCATED, "GIF ends at byte $available inside a block")
    }

    private fun finish(): GifStep {
        if (frameCount == 0) throw GifDecodeException(Reason.NO_FRAMES, "GIF has no frames")
        allFramesKnown = true
        return GifStep.End
    }

    private companion object {
        const val NOT_STARTED = -1L
        const val INITIAL_FRAME_SLOTS = 64
        const val DISPOSE_NONE = 0
        const val DISPOSE_BACKGROUND = 2
        const val DISPOSE_PREVIOUS = 3
        const val TRANSPARENT = 0
        const val MS_PER_CENTISECOND = 10
        const val MIN_HONOURED_DELAY_MS = 10
        const val CLAMPED_DELAY_MS = 100
    }
}
