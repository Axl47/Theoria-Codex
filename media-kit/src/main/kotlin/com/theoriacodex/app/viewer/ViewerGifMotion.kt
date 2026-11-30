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
)

internal fun gifMotionMayStart(policy: MediaMotionStart, progress: GifMotionProgress): Boolean = when {
    progress.complete -> true
    progress.arrivedFrames < 2 -> false
    policy == MediaMotionStart.INSTANT -> true
    else -> progress.leadReady() || progress.onPace()
}

private fun GifMotionProgress.leadReady(): Boolean =
    arrivedPlayMs >= GIF_MOTION_LEAD_MS && (totalBytes == null || arrivedBytes >= totalBytes * GIF_MOTION_LEAD_FRACTION)

private fun GifMotionProgress.onPace(): Boolean {
    val total = totalBytes ?: return false
    val rate = bytesPerSecond?.takeIf { it > 0.0 } ?: return false
    if (arrivedFrames < GIF_MOTION_PACE_MIN_FRAMES || arrivedBytes <= 0L) return false
    val remainingDownloadMs = (total - arrivedBytes).coerceAtLeast(0L) / rate * MS_PER_SECOND
    val playUntilEndMs = arrivedPlayMs.toDouble() * total / arrivedBytes
    return remainingDownloadMs <= playUntilEndMs
}

internal class TransferRate(private val clock: () -> Long) {
    private var startedAt = -1L
    private var startBytes = 0L
    var bytesPerSecond: Double? = null
        private set

    fun observe(bytes: Long) {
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
