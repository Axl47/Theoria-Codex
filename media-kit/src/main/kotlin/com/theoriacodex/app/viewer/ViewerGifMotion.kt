package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.debugDiagnosticsEnabled

object ViewerGifMotionStart {
    @Volatile private var debugChoice = MediaMotionStart.ADAPTIVE_GATE

    val policy: MediaMotionStart get() = if (debugDiagnosticsEnabled) debugChoice else MediaMotionStart.ADAPTIVE_GATE

    fun chooseForDebug(policy: MediaMotionStart) {
        if (debugDiagnosticsEnabled) debugChoice = policy
    }
}

internal class GifMotionProgress(
    val arrivedPlayMs: Long,
    val arrivedFrames: Int,
    val arrivedBytes: Long,
    val totalBytes: Long?,
    val bytesPerSecond: Double?,
    val complete: Boolean,
    val stepBytes: Long = 0L,
)

enum class GifMotionRule { COMPLETE, INSTANT, PACE, LEAD }

class GifMotionOpening(val rule: GifMotionRule, val arrivedBytes: Long, val arrivedPlayMs: Long, val bytesPerSecond: Double?)

internal fun gifMotionRule(policy: MediaMotionStart, progress: GifMotionProgress, heldAtMs: Long? = null): GifMotionRule? = when {
    progress.complete -> GifMotionRule.COMPLETE
    progress.arrivedFrames < 2 -> null
    policy == MediaMotionStart.INSTANT -> GifMotionRule.INSTANT
    progress.onPaceFrom(heldAtMs ?: 0L) -> GifMotionRule.PACE
    progress.leadFrom(heldAtMs) && (policy == MediaMotionStart.ADAPTIVE_GATE || progress.totalBytes == null) -> GifMotionRule.LEAD
    else -> null
}

private fun GifMotionProgress.leadFrom(heldAtMs: Long?): Boolean = when (heldAtMs) {
    null -> arrivedPlayMs >= GIF_MOTION_LEAD_MS && (totalBytes == null || arrivedBytes >= totalBytes * GIF_MOTION_LEAD_FRACTION)
    else -> arrivedPlayMs - heldAtMs >= GIF_MOTION_LEAD_MS
}

private fun GifMotionProgress.onPaceFrom(positionMs: Long): Boolean {
    val total = totalBytes ?: return false
    val rate = bytesPerSecond?.takeIf { it > 0.0 } ?: return false
    if (arrivedFrames < GIF_MOTION_PACE_MIN_FRAMES || arrivedBytes <= 0L) return false
    val remaining = (total - arrivedBytes).coerceAtLeast(0L)
    val lagMs = minOf(stepBytes, remaining) / rate * MS_PER_SECOND
    val remainingDownloadMs = remaining / rate * MS_PER_SECOND + lagMs
    val playUntilEndMs = arrivedPlayMs.toDouble() * total / arrivedBytes - positionMs
    return remainingDownloadMs <= playUntilEndMs && lagMs <= arrivedPlayMs - positionMs
}

internal class TransferRate(private val clock: () -> Long) {
    private var startedAt = -1L
    private var startBytes = 0L
    private var lastBytes = -1L
    var bytesPerSecond: Double? = null
        private set
    var stepBytes = 0L
        private set

    fun observe(bytes: Long) {
        if (bytes <= 0L) return
        if (lastBytes >= 0L) stepBytes = maxOf(stepBytes, bytes - lastBytes)
        lastBytes = bytes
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
private const val MS_PER_SECOND = 1_000.0
