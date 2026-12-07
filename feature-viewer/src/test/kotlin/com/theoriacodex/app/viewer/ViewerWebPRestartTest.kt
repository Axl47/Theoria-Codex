package com.theoriacodex.app.viewer

import android.graphics.drawable.Animatable
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerWebPRestartTest {
    private class Decoder(var running: Boolean) : Animatable {
        var resets = 0
        var ends = 0
        var starts = 0

        override fun start() {
            if (running) ends += 1
            running = true
            starts += 1
        }

        override fun stop() {
            running = false
        }

        override fun isRunning() = running
    }

    @Test fun `a restart resets a running WebP in place without the stop that reports an end, and starts a stopped one only while playing (ADR 0259)`() {
        val running = Decoder(running = true).apply { restartInPlace({ resets += 1 }, playing = true) }
        assertEquals(Triple(1, 0, 0), Triple(running.resets, running.starts, running.ends))

        val stopped = Decoder(running = false).apply { restartInPlace({ resets += 1 }, playing = true) }
        assertEquals(Triple(1, 1, 0), Triple(stopped.resets, stopped.starts, stopped.ends))

        val paused = Decoder(running = false).apply { restartInPlace({ resets += 1 }, playing = false) }
        assertEquals(Triple(1, 0, 0), Triple(paused.resets, paused.starts, paused.ends))
    }
}
