@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

fun VideoPlaybackInfrastructure.feedReader(request: VideoPlaybackRequest) =
    playbackDataSourceFactory(request, boundedLocks = true).createDataSource()

fun VideoPlaybackRequest.feedSpec(position: Long, length: Long) = androidx.media3.datasource.DataSpec.Builder()
    .setUri(location).setKey(transferKey).setPosition(position).setLength(length).build()

fun VideoPlaybackInfrastructure.claimed(request: VideoPlaybackRequest) = isEarlyHeadAdopted(request)

suspend fun okhttp3.Call.awaitVideoWriterClose() {
    checkNotNull(request().tag(VideoTransfers.Transfer::class.java)).job.join()
}
