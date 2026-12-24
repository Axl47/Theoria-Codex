package com.theoriacodex.app.viewer

internal class GifMotionProgress(
    val arrivedPlayMs: Long,
    val arrivedFrames: Int,
    val arrivedBytes: Long,
    val totalBytes: Long?,
    val bytesPerSecond: Double?,
    val complete: Boolean,
)

enum class GifMotionRule { COMPLETE, PACE, LEAD }

class GifMotionOpening(val rule: GifMotionRule, val arrivedBytes: Long, val arrivedPlayMs: Long, val bytesPerSecond: Double?)

internal fun gifMotionRule(progress: GifMotionProgress, playableFromMs: Long? = null, held: Boolean = false): GifMotionRule? = when {
    progress.complete -> GifMotionRule.COMPLETE
    progress.arrivedFrames < 2 -> null
    !held && progress.onPaceFrom(playableFromMs ?: 0L) -> GifMotionRule.PACE
    progress.leadFrom(playableFromMs) -> GifMotionRule.LEAD
    else -> null
}

private fun GifMotionProgress.leadFrom(playableFromMs: Long?): Boolean = when (playableFromMs) {
    null -> arrivedPlayMs >= GIF_MOTION_LEAD_MS && (totalBytes == null || arrivedBytes >= totalBytes * GIF_MOTION_LEAD_FRACTION)
    else -> arrivedPlayMs - playableFromMs >= GIF_MOTION_LEAD_MS
}

private fun GifMotionProgress.onPaceFrom(positionMs: Long): Boolean {
    val total = totalBytes ?: return false
    val rate = bytesPerSecond?.takeIf { it > 0.0 } ?: return false
    if (arrivedFrames < GIF_MOTION_PACE_MIN_FRAMES || arrivedBytes <= 0L) return false
    val remainingDownloadMs = (total - arrivedBytes).coerceAtLeast(0L) / rate * MS_PER_SECOND
    val playUntilEndMs = arrivedPlayMs.toDouble() * total / arrivedBytes - positionMs
    return remainingDownloadMs <= playUntilEndMs
}

internal class TransferRate(private val clock: () -> Long) {
    private var startedAt = -1L
    private var startBytes = 0L
    var bytesPerSecond: Double? = null
        private set

    fun observe(bytes: Long) {
        if (bytes <= 0L) return
        val now = clock()
        if (startedAt < 0L) {
            startedAt = now
            startBytes = bytes
            return
        }
        val elapsed = now - startedAt
        if (elapsed >= GIF_MOTION_RATE_WINDOW_MS) bytesPerSecond = (bytes - startBytes) * MS_PER_SECOND / elapsed
    }
}

internal const val GIF_MOTION_LEAD_MS = 1_500L
internal const val GIF_MOTION_LEAD_FRACTION = 0.15
internal const val GIF_MOTION_PACE_MIN_FRAMES = 4
internal const val GIF_MOTION_RATE_WINDOW_MS = 500L
internal const val GIF_HELD_MARGIN_MS = 2L
private const val MS_PER_SECOND = 1_000.0
