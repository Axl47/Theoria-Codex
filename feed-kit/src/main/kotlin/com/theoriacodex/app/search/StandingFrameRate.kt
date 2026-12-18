package com.theoriacodex.app.search

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalView
import com.theoriacodex.app.ui.findActivity
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

@Composable
internal fun StandingFrameRateHold(holding: () -> Boolean) {
    val view = LocalView.current
    val latestHolding by rememberUpdatedState(holding)
    LaunchedEffect(view) {
        val window = view.context.findActivity()?.window ?: return@LaunchedEffect
        withContext(Dispatchers.Main.immediate) {
            snapshotFlow { latestHolding() }.collectLatest { held ->
                if (!held) return@collectLatest
                val frameRate = window.standingFrameRate()
                frameRate.hold()
                try {
                    awaitCancellation()
                } finally {
                    frameRate.release()
                }
            }
        }
    }
}

private val mainHandler = Handler(Looper.getMainLooper())

private val windowFrameRates = WeakHashMap<Window, StandingFrameRate>()

private fun Window.standingFrameRate(): StandingFrameRate = windowFrameRates.getOrPut(this) {
    val window = WeakReference(this)
    StandingFrameRate(
        apply = { rate -> window.get()?.run { attributes = attributes.apply { preferredRefreshRate = rate } } },
        clock = SystemClock::uptimeMillis,
        schedule = { delayMs, block -> mainHandler.postDelayed(block, delayMs) },
    ).also { frameRate ->
        frameRate.onFocus(decorView.hasWindowFocus())
        callback?.let { callback = InputReportingCallback(it, frameRate) }
    }
}

internal class StandingFrameRate(
    private val apply: (Float) -> Unit,
    private val clock: () -> Long,
    private val schedule: (delayMs: Long, block: () -> Unit) -> Unit,
) {
    private var holds = 0
    private var touching = false
    private var focused = true
    private var lastInputMs: Long? = null
    private var applied = UNCAPPED
    private var checkScheduled = false

    fun hold() {
        holds++
        update()
    }

    fun release() {
        holds--
        update()
    }

    fun onTouch(action: Int) {
        when (action) {
            MotionEvent.ACTION_DOWN -> touching = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                lastInputMs = clock()
            }
            else -> return
        }
        update()
    }

    fun onInput() {
        lastInputMs = clock()
        update()
    }

    fun onFocus(hasFocus: Boolean) {
        if (focused == hasFocus) return
        focused = hasFocus
        lastInputMs = clock()
        update()
    }

    private fun update() {
        val quietLeftMs = lastInputMs?.let { it + TOUCH_QUIET_MS - clock() } ?: 0L
        val wanted = holds > 0 && !touching && focused
        val rate = if (wanted && quietLeftMs <= 0L) STANDING_FEED_FRAME_RATE else UNCAPPED
        if (rate != applied) {
            applied = rate
            apply(rate)
        }
        if (wanted && quietLeftMs > 0L && !checkScheduled) {
            checkScheduled = true
            schedule(quietLeftMs) {
                checkScheduled = false
                update()
            }
        }
    }

    companion object {
        const val UNCAPPED = 0f
        const val STANDING_FEED_FRAME_RATE = 60f
        const val TOUCH_QUIET_MS = 1_000L
    }
}

private class InputReportingCallback(
    private val delegate: Window.Callback,
    private val frameRate: StandingFrameRate,
) : Window.Callback by delegate {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        frameRate.onTouch(event.actionMasked)
        return delegate.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        frameRate.onInput()
        return delegate.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        frameRate.onInput()
        return delegate.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        frameRate.onFocus(hasFocus)
        delegate.onWindowFocusChanged(hasFocus)
    }

    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        delegate.onProvideKeyboardShortcuts(data, menu, deviceId)

    override fun onPointerCaptureChanged(hasCapture: Boolean) = delegate.onPointerCaptureChanged(hasCapture)
}
