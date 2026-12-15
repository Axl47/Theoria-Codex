package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.media.postMediaIsPreviewStandIn

internal fun ViewerUiState.reduceMediaFailed(action: ViewerAction.MediaFailed): ViewerReduction =
    this.ifCurrentSession(action.session) {
        val failedMediaKey = action.error.mediaKey
        if ((failedMediaKey != null && failedMediaKey != currentMedia?.key) ||
            (action.loadGeneration != null && action.loadGeneration != currentMedia?.loadGeneration)
        ) {
            this
        } else {
            withCurrentMediaReadiness(false).copy(
                mediaError = action.error,
                controls = controls.copy(
                    playback = controls.playback.copy(playing = false),
                ),
            )
        }
    }

internal fun ViewerUiState.reduceMediaReady(action: ViewerAction.MediaReady, nowMs: Long): ViewerReduction =
    this.ifCurrentSession(action.session) {
        val pageIndex = pages.indexOfFirst { page -> page.post.id == action.key.postId }
        val page = pages.getOrNull(pageIndex) ?: return@ifCurrentSession this
        val mediaIndex = page.media.indexOfFirst { media -> media.key == action.key && media.loadGeneration == action.loadGeneration }
        if (mediaIndex < 0) return@ifCurrentSession this
        val readied = if (page.media[mediaIndex].ready == action.ready) this else copy(
            pages = pages.toMutableList().also { updated ->
                updated[pageIndex] = page.copy(media = page.media.toMutableList().also { it[mediaIndex] = it[mediaIndex].copy(ready = action.ready) })
            },
        )
        if (action.ready && currentMedia?.key == action.key && !page.standsInForFailedLookup) {
            readied.copy(mediaError = null).channelMediaReady(action.key, nowMs)
        } else readied
    }

private fun ViewerUiState.withCurrentMediaReadiness(ready: Boolean): ViewerUiState {
    val page = currentPage ?: return this
    val media = currentMedia ?: return this
    if (media.ready == ready) return this
    val updatedMedia = page.media.toMutableList().also { it[page.selectedMediaIndex] = media.copy(ready = ready) }
    return copy(pages = pages.toMutableList().also { it[currentPageIndex] = page.copy(media = updatedMedia) })
}

internal fun ViewerUiState.resolutionFailed(action: ViewerAction.ResolutionFailed): ViewerUiState {
    val updated = updateResolution(action.postId) { current ->
        current.copy(
            status = ViewerResolutionStatus.FAILED,
            message = action.message,
            recoverable = action.recoverable,
        )
    }
    if (action.postId != currentPage?.post?.id) return updated

    val failedPage = updated.pages.firstOrNull { page -> page.post.id == action.postId }
    val mediaKey = failedPage?.selectedMedia?.key
    if (action.recoverable && failedPage?.selectedMedia?.ready == true && !failedPage.standsInForFailedLookup) return updated
    val error = if (action.recoverable && mediaKey != null) {
        ViewerMediaError.Recoverable(
            mediaKey = mediaKey,
            message = action.message,
            retryCount = failedPage.resolution.attempt,
        )
    } else {
        ViewerMediaError.Fatal(mediaKey = mediaKey, message = action.message)
    }
    return updated.copy(
        mediaError = error,
        controls = updated.controls.copy(
            playback = updated.controls.playback.copy(
                playing = action.recoverable && updated.controls.playback.playing,
            ),
        ),
    )
}

private val ViewerPageState.standsInForFailedLookup: Boolean
    get() = resolution.status == ViewerResolutionStatus.FAILED && postMediaIsPreviewStandIn(post)

internal fun ViewerUiState.retryMedia(session: ViewerSessionIdentity): ViewerReduction {
    val recoverable = mediaError as? ViewerMediaError.Recoverable ?: return ViewerReduction(this)
    val pageIndex = pages.indexOfFirst { page -> page.post.id == recoverable.mediaKey.postId }
    if (pageIndex < 0) return ViewerReduction(this)
    val page = pages[pageIndex]
    val mediaIndex = page.media.indexOfFirst { media -> media.key == recoverable.mediaKey }
    if (mediaIndex < 0) return ViewerReduction(this)
    val retriedMedia = page.media[mediaIndex].copy(
        loadGeneration = page.media[mediaIndex].loadGeneration + 1L,
        ready = false,
    )
    val updatedMedia = page.media.toMutableList().also { media -> media[mediaIndex] = retriedMedia }
    val updatedPages = pages.toMutableList().also { currentPages ->
        currentPages[pageIndex] = page.copy(media = updatedMedia)
    }
    val retried = copy(
        pages = updatedPages,
        mediaError = null,
        controls = controls.copy(playback = controls.playback.copy(playing = controls.playback.available)),
    ).resumeAdvance()
    if (page.resolution.status == ViewerResolutionStatus.FAILED && page.resolution.recoverable) {
        return retried.requestResolution(session, page.post.id)
    }
    if (retriedMedia.ref.streams.isNotEmpty()) return ViewerReduction(retried)
    return ViewerReduction(retried, listOf(ViewerEffect.RetryMedia(session, recoverable.mediaKey)))
}
