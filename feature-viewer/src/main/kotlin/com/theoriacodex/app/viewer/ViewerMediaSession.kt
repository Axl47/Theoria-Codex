@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.content.Context
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.session.MediaSession

fun createViewerMediaSession(
    context: Context,
    player: Player,
    onPlaybackIntentChanged: (Boolean) -> Unit,
): MediaSession {
    val controlledPlayer = object : ForwardingPlayer(player) {
        override fun play() {
            onPlaybackIntentChanged(true)
            super.play()
        }
        override fun pause() {
            onPlaybackIntentChanged(false)
            super.pause()
        }
        override fun setPlayWhenReady(playWhenReady: Boolean) {
            onPlaybackIntentChanged(playWhenReady)
            super.setPlayWhenReady(playWhenReady)
        }
        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().removeAll(*VIEWER_SESSION_WITHHELD_COMMANDS).build()
        override fun isCommandAvailable(command: Int) = command !in VIEWER_SESSION_WITHHELD_COMMANDS && super.isCommandAvailable(command)
        override fun setRepeatMode(repeatMode: Int) = Unit
        override fun seekToNext() = Unit
        override fun seekToNextMediaItem() = Unit
        override fun seekToPreviousMediaItem() = Unit
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (mediaItemIndex == currentMediaItemIndex) super.seekTo(mediaItemIndex, positionMs)
        }
        override fun seekToDefaultPosition(mediaItemIndex: Int) {
            if (mediaItemIndex == currentMediaItemIndex) super.seekToDefaultPosition(mediaItemIndex)
        }
    }
    return MediaSession.Builder(context.applicationContext, controlledPlayer)
        .setId("theoria-viewer-${java.util.UUID.randomUUID()}")
        .build()
}

private val VIEWER_SESSION_WITHHELD_COMMANDS = intArrayOf(
    Player.COMMAND_SET_REPEAT_MODE,
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
    Player.COMMAND_CHANGE_MEDIA_ITEMS,
    Player.COMMAND_SET_MEDIA_ITEM,
)

fun attachViewerMediaSession(
    lifecycle: androidx.lifecycle.Lifecycle,
    create: () -> java.io.Closeable,
): java.io.Closeable {
    var session: java.io.Closeable? = null
    fun reconcile() {
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            if (session == null) session = create()
        } else {
            session?.close()
            session = null
        }
    }
    val observer = androidx.lifecycle.LifecycleEventObserver { _, _ -> reconcile() }
    lifecycle.addObserver(observer)
    reconcile()
    return java.io.Closeable {
        lifecycle.removeObserver(observer)
        session?.close()
        session = null
    }
}
