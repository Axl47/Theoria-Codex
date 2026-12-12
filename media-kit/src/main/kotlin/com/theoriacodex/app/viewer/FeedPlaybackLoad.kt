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
    private val busy = MutableStateFlow(emptySet<AnalyticsListener>())

    val idle: Flow<Boolean> = busy.map { it.isEmpty() }.distinctUntilChanged()

    fun listener(): AnalyticsListener = object : AnalyticsListener {
        private var buffering = false
        private var loading = false
        private var playWhenReady = false

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            buffering = state == Player.STATE_BUFFERING
            publish()
        }

        override fun onIsLoadingChanged(eventTime: AnalyticsListener.EventTime, isLoading: Boolean) {
            loading = isLoading
            publish()
        }

        override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
            this.playWhenReady = playWhenReady
            publish()
        }

        override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
            busy.update { players -> players - this }
        }

        private fun publish() = busy.update { players ->
            if (loading || (buffering && playWhenReady)) players + this else players - this
        }
    }
}
