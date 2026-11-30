package com.theoriacodex.app.media.gif

class GifTimeline internal constructor(
    private val ends: LongArray,
    val frameCount: Int,
    val complete: Boolean,
    val loopCount: Int?,
    val indexedBytes: Long,
    val width: Int,
    val height: Int,
) {
    val durationMs: Long get() = if (frameCount == 0) 0L else ends[frameCount - 1]

    fun frameEndMs(index: Int): Long {
        require(index in 0 until frameCount) { "Frame $index has not arrived" }
        return ends[index]
    }

    fun frameAt(positionMs: Long): Int {
        if (frameCount == 0) return 0
        val found = ends.binarySearch(positionMs.coerceAtLeast(0L), 0, frameCount)
        return (if (found >= 0) found + 1 else -found - 1).coerceAtMost(frameCount - 1)
    }
}

class GifFrameIndex(input: GifInput, private val limits: GifLimits = GifLimits()) {
    private val walker = GifBlockWalker(input)
    private var ends = LongArray(INITIAL_FRAME_SLOTS)
    private var frames = 0
    private var delayCentiseconds = 0
    private var complete = false
    private var loopCount: Int? = null
    private var indexedBytes = 0L
    private var width = 0
    private var height = 0

    val hasHeader: Boolean get() = width > 0

    fun advance(available: Long, inputComplete: Boolean, frameLimit: Int = Int.MAX_VALUE): GifTimeline {
        while (!complete && !(hasHeader && frames >= frameLimit)) {
            when (walker.next(available)) {
                GifToken.NEED_DATA -> {
                    if (inputComplete) end { walker.requireEndAt(available, frames) }
                    break
                }
                GifToken.HEADER -> readHeader()
                GifToken.GRAPHIC_CONTROL -> delayCentiseconds = walker.delayCentiseconds
                GifToken.LOOP -> loopCount = walker.loopCount
                GifToken.IMAGE -> walker.requireFrame(frames, isNew = true, limits)
                GifToken.IMAGE_END -> endFrame()
                GifToken.TRAILER -> end { }
                GifToken.IMAGE_DATA -> Unit
            }
        }
        return GifTimeline(ends, frames, complete, loopCount, indexedBytes, width, height)
    }

    private fun readHeader() {
        walker.requireCanvas(limits)
        width = walker.canvasWidth
        height = walker.canvasHeight
    }

    private fun endFrame() {
        if (frames == ends.size) ends = ends.copyOf((ends.size * 2).coerceAtMost(limits.maxFrames))
        ends[frames] = (if (frames == 0) 0L else ends[frames - 1]) + gifFrameDelayMs(delayCentiseconds)
        frames += 1
        delayCentiseconds = 0
        indexedBytes = walker.position
    }

    private inline fun end(check: () -> Unit) {
        check()
        requireGifFrames(frames)
        complete = true
    }

    private companion object {
        const val INITIAL_FRAME_SLOTS = 64
    }
}
