@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.Player
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal enum class FeedLoad { IDLE, LOADING, BUFFERING }

internal class FeedPlaybackLoad {
    private val players = MutableStateFlow(emptyMap<AnalyticsListener, FeedLoad>())

    val load: Flow<FeedLoad> = players.map { loads -> loads.values.maxOrNull() ?: FeedLoad.IDLE }.distinctUntilChanged()

    fun listener(): AnalyticsListener = object : AnalyticsListener {
        private var state = Player.STATE_IDLE
        private var loading = false

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            this.state = state
            publish()
        }

        override fun onIsLoadingChanged(eventTime: AnalyticsListener.EventTime, isLoading: Boolean) {
            loading = isLoading
            publish()
        }

        override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
            players.update { loads -> loads - this }
        }

        private fun publish() {
            val load = when {
                state == Player.STATE_BUFFERING -> FeedLoad.BUFFERING
                loading -> FeedLoad.LOADING
                else -> FeedLoad.IDLE
            }
            players.update { loads -> if (load == FeedLoad.IDLE) loads - this else loads + (this to load) }
        }
    }
}
