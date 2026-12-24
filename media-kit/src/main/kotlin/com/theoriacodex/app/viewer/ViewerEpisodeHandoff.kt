@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.Handler
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.theoriacodex.app.diagnostics.MediaStartListener

internal const val VIEWER_EPISODE_HANDOFF_MS = 2_000L

val Player.playsNextEpisode: Boolean get() = currentMediaItemIndex > 0

class ViewerItemEnd : Player.Listener {
    var ended = false
        private set

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        ended = !playWhenReady && (ended || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) ended = false
    }
}

internal class ViewerEpisodeHandoff(
    private val infrastructure: VideoPlaybackInfrastructure,
    private val handler: Handler,
    private val release: (VideoPlayerLease) -> Unit,
) {
    private val queued = HashMap<VideoPlayerLease, Queued>()
    private val parked = HashMap<VideoPlayerLease, Runnable>()

    private class Queued(val request: VideoPlaybackRequest) {
        val end = ViewerItemEnd()
    }

    fun queue(lease: VideoPlayerLease, next: VideoPlaybackRequest?, rollsOn: Boolean) {
        val player = lease.player
        if (lease in parked) return
        if (player.playsNextEpisode) {
            if (next == null) takeBack(lease)
            return
        }
        val current = queued[lease]
        if (current != null && current.request == next) {
            player.pauseAtEndOfMediaItems = !rollsOn
            return
        }
        current?.let { forget(lease) }
        if (next == null) return
        val bound = infrastructure.bind(next, transfers = MediaStartListener.of(player)?.queueTransfers(), viewerLease = lease)
        player.addMediaSource(bound.mediaSourceFactory.createMediaSource(bound.mediaItem))
        player.pauseAtEndOfMediaItems = !rollsOn
        queued[lease] = Queued(next).also { player.addListener(it.end) }
    }

    fun parks(lease: VideoPlayerLease): Boolean {
        if (lease in parked) return true
        val player = lease.player
        val rolledOn = player.playsNextEpisode
        if (!rolledOn && queued[lease]?.end?.ended != true) {
            forget(lease)
            return false
        }
        if (rolledOn) handler.post { if (lease in parked) player.pause() } else player.pause()
        val expiry = Runnable { if (lease in parked) unpark(lease) }
        parked[lease] = expiry
        handler.postDelayed(expiry, VIEWER_EPISODE_HANDOFF_MS)
        return true
    }

    fun claim(playback: VideoPlaybackRequest, startMs: Long): VideoPlayerLease? {
        val lease = parked.keys.firstOrNull { queued[it]?.request == playback && it.player.playerError == null }
        parked.keys.filter { it != lease }.forEach(::unpark)
        lease ?: return null
        parked.remove(lease)?.let(handler::removeCallbacks)
        queued.remove(lease)?.let { lease.player.removeListener(it.end) }
        lease.player.apply {
            pauseAtEndOfMediaItems = false
            if (!playsNextEpisode) seekTo(1, startMs)
            removeMediaItem(0)
            setScrubbingModeEnabled(false)
        }
        return lease
    }

    private fun takeBack(lease: VideoPlayerLease) {
        lease.player.apply {
            pause()
            seekTo(0, currentTimeline.getWindow(0, Timeline.Window()).durationMs.coerceAtLeast(0L))
        }
        forget(lease)
    }

    private fun unpark(lease: VideoPlayerLease) {
        parked.remove(lease)?.let(handler::removeCallbacks)
        forget(lease)
        release(lease)
    }

    private fun forget(lease: VideoPlayerLease) {
        val current = queued.remove(lease) ?: return
        lease.player.apply {
            removeListener(current.end)
            pauseAtEndOfMediaItems = false
            if (mediaItemCount > 1) removeMediaItems(1, mediaItemCount)
        }
    }
}
