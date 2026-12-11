@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.Player
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal class FeedPlaybackLoad {
    private val buffering = MutableStateFlow(emptySet<AnalyticsListener>())

    val quiet: Flow<Boolean> = buffering.map { it.isEmpty() }.distinctUntilChanged()

    fun listener(): AnalyticsListener = object : AnalyticsListener {
        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            buffering.update { players -> if (state == Player.STATE_BUFFERING) players + this else players - this }
        }

        override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
            buffering.update { players -> players - this }
        }
    }
}
