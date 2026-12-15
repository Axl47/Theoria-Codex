package com.theoriacodex.app.recommend

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ForYouPlayRequest {
    private val playing = MutableStateFlow<ForYouLevel?>(null)

    val request: StateFlow<ForYouLevel?> = playing.asStateFlow()
    private var playToken = 0L
    private var armedPlay: Long? = null

    fun arm(): Long = (++playToken).also { armedPlay = it }

    fun opened(level: ForYouLevel, play: Long?) {
        if (play != null && play == armedPlay) {
            armedPlay = null
            playing.value = level
        }
    }

    fun drop() {
        armedPlay = null
        playing.value = null
    }

    fun take(level: ForYouLevel): Boolean = playing.compareAndSet(level, null)

    fun cancel(level: ForYouLevel) {
        playing.compareAndSet(level, null)
    }

    fun clear() {
        playing.value = null
    }
}
