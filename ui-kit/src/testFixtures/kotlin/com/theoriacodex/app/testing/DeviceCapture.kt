package com.theoriacodex.app.testing

import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage

private const val STUCK_DEVICE_MS = 30_000L

fun SemanticsNodeInteraction.captureFromDevice(): ImageBitmap {
    fetchSemanticsNode()
    val deadline = SystemClock.uptimeMillis() + STUCK_DEVICE_MS
    while (true) {
        runCatching { return captureToImage() }.onFailure { late ->
            val timedOut = late is AssertionError || late is ComposeTimeoutException
            if (!timedOut || SystemClock.uptimeMillis() > deadline) throw late
        }
    }
}
