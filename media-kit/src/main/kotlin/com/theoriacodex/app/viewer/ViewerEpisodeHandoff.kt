@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.Handler
import androidx.media3.common.Player

internal const val VIEWER_EPISODE_HANDOFF_MS = 2_000L

internal class ViewerEpisodeHandoff(
    private val bind: (VideoPlaybackRequest) -> BoundVideoPlaybackRequest,
    private val handler: Handler,
    private val release: (VideoPlayerLease) -> Unit,
) {
    private val queued = HashMap<VideoPlayerLease, Queued>()
    private val parked = HashMap<VideoPlayerLease, Runnable>()

    private class Queued(val request: VideoPlaybackRequest) : Player.Listener {
        var ended = false

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            ended = !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
        }
    }

    fun queue(lease: VideoPlayerLease, next: VideoPlaybackRequest?) {
        val current = queued[lease]
        if (current?.request == next || lease in parked) return
        current?.let { forget(lease) }
        if (next == null) return
        val player = lease.player
        val bound = bind(next)
        player.addMediaSource(bound.mediaSourceFactory.createMediaSource(bound.mediaItem))
        player.pauseAtEndOfMediaItems = true
        queued[lease] = Queued(next).also(player::addListener)
    }

    fun parks(lease: VideoPlayerLease): Boolean {
        if (lease in parked) return true
        if (queued[lease]?.ended != true) {
            forget(lease)
            return false
        }
        val expiry = Runnable {
            if (parked.remove(lease) != null) {
                forget(lease)
                release(lease)
            }
        }
        parked[lease] = expiry
        handler.postDelayed(expiry, VIEWER_EPISODE_HANDOFF_MS)
        return true
    }

    fun claim(playback: VideoPlaybackRequest, startMs: Long): VideoPlayerLease? {
        val lease = parked.keys.firstOrNull { queued[it]?.request == playback } ?: return null
        parked.remove(lease)?.let(handler::removeCallbacks)
        if (lease.player.playerError != null) {
            forget(lease)
            release(lease)
            return null
        }
        queued.remove(lease)?.let(lease.player::removeListener)
        lease.player.apply {
            pauseAtEndOfMediaItems = false
            seekTo(1, startMs)
            removeMediaItem(0)
        }
        return lease
    }

    private fun forget(lease: VideoPlayerLease) {
        val current = queued.remove(lease) ?: return
        lease.player.apply {
            removeListener(current)
            pauseAtEndOfMediaItems = false
            if (mediaItemCount > 1) removeMediaItems(1, mediaItemCount)
        }
    }
}
