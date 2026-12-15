package com.theoriacodex.app

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.printToString

internal const val DEVICE_WAITS_TAG = "DeviceWaits"
internal const val DEVICE_WAIT_MS = 10_000L
internal const val FRAME_MS = 16L

internal fun ComposeTestRule.waitFor(
    what: String,
    timeoutMillis: Long = DEVICE_WAIT_MS,
    diagnostics: () -> String = { semanticsTree() },
    clockStepMillis: Long = 0,
    condition: () -> Boolean,
) {
    val startedAt = SystemClock.elapsedRealtime()
    fun log(outcome: String) = Log.i(DEVICE_WAITS_TAG, "$outcome after ${SystemClock.elapsedRealtime() - startedAt} of $timeoutMillis ms: $what")
    try {
        waitUntil(conditionDescription = what, timeoutMillis = timeoutMillis) {
            if (clockStepMillis > 0) mainClock.advanceTimeBy(clockStepMillis)
            condition()
        }
    } catch (timeout: ComposeTimeoutException) {
        log("Timed out")
        val state = runCatching(diagnostics).getOrElse { "Diagnostics failed: $it" }
        throw ComposeTimeoutException("${timeout.message}\n$state").apply { initCause(timeout) }
    }
    log("Met")
}

internal fun <T> ComposeTestRule.waitForValue(
    what: String,
    expected: T,
    timeoutMillis: Long = DEVICE_WAIT_MS,
    actual: () -> T,
) {
    var last: T? = null
    waitFor(what, timeoutMillis, diagnostics = { "expected $expected, last saw $last\n${semanticsTree()}" }) {
        actual().also { last = it } == expected
    }
}

internal fun ComposeTestRule.semanticsTree(): String =
    runCatching { onAllNodes(isRoot(), useUnmergedTree = true).printToString(maxDepth = Int.MAX_VALUE) }
        .getOrElse { "No semantics tree: $it" }

internal class FrameStepper(private val compose: ComposeTestRule) {
    private var steppedAt = SystemClock.uptimeMillis()

    val clockAt: Long get() = compose.mainClock.currentTime

    fun run(durationMillis: Long) {
        val until = SystemClock.uptimeMillis() + durationMillis
        while (SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(FRAME_MS)
            val now = SystemClock.uptimeMillis()
            compose.mainClock.advanceTimeBy(now - steppedAt)
            steppedAt = now
        }
    }

    fun skipToNow() {
        steppedAt = SystemClock.uptimeMillis()
    }
}
