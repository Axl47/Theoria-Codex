package com.theoriacodex.app.fixtures

import kotlin.math.abs

data class PlayheadReading(val positionSeconds: Int, val clockMillis: Long)

class LoopProof(private val fileSeconds: Int) {
    fun loopLengthSeconds(before: PlayheadReading, after: PlayheadReading): Double? {
        val elapsedSeconds = (after.clockMillis - before.clockMillis) / MILLIS_PER_SECOND
        if (after.positionSeconds >= before.positionSeconds ||
            elapsedSeconds <= 0.0 ||
            elapsedSeconds >= fileSeconds ||
            elapsedSeconds >= before.positionSeconds
        ) {
            return null
        }
        return before.positionSeconds + elapsedSeconds - after.positionSeconds
    }

    fun coversTheFile(loopSeconds: Double): Boolean = abs(loopSeconds - fileSeconds) <= TOLERANCE_SECONDS

    private companion object {
        const val MILLIS_PER_SECOND = 1_000.0
        const val TOLERANCE_SECONDS = 2.0
    }
}
