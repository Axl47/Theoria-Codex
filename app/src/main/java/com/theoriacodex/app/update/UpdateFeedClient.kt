package com.theoriacodex.app.update

interface UpdateFeedClient {
    suspend fun fetchReleases(etag: String?): ReleaseFeedResponse
}

sealed interface ReleaseFeedResponse {
    data class Releases(val releases: List<RemoteUpdate>, val etag: String?) : ReleaseFeedResponse
    data object NotModified : ReleaseFeedResponse
    data class Throttled(val retryAfterSeconds: Long?, val resetEpochSeconds: Long?) : ReleaseFeedResponse
}
