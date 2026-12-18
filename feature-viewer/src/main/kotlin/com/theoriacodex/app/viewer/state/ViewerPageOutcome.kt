package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.media.postMediaIsPreviewStandIn

internal fun ViewerUiState.reduceMediaFailed(action: ViewerAction.MediaFailed): ViewerReduction =
    this.ifCurrentSession(action.session) {
        val key = action.error.mediaKey ?: currentMedia?.key
        val selected = key == currentMedia?.key
        val media = pages.firstOrNull { page -> page.post.id == key?.postId }?.media?.firstOrNull { it.key == key }
        val named = media != null || selected
        if (!named || (action.loadGeneration != null && action.loadGeneration != media?.loadGeneration)) return@ifCurrentSession this
        val kept = if (media == null) this else withMedia(media.key, media.loadGeneration) {
            it.copy(ready = false, showsPreviewFallback = false, failure = action.error, everFailed = true)
        }
        if (selected) kept.stoppedBy(action.error) else kept
    }

internal fun ViewerUiState.showingSelectedOutcome(): ViewerUiState {
    val page = currentPage ?: return copy(mediaError = null)
    page.selectedMedia?.failure?.let { return stoppedBy(it) }
    return copy(mediaError = page.lookupError().takeIf { page.failedForGood })
}

internal fun ViewerUiState.withoutCurrentFailure(): ViewerUiState {
    val media = currentMedia?.takeIf { it.failure != null } ?: return this
    return withMedia(media.key, media.loadGeneration) { it.copy(failure = null) }
}

private fun ViewerUiState.stoppedBy(error: ViewerMediaError): ViewerUiState = copy(
    mediaError = error,
    controls = controls.copy(playback = controls.playback.copy(playing = false)),
)

internal fun ViewerUiState.reduceMediaReady(action: ViewerAction.MediaReady, nowMs: Long): ViewerReduction =
    this.ifCurrentSession(action.session) {
        val pageIndex = pages.indexOfFirst { page -> page.post.id == action.key.postId }
        val page = pages.getOrNull(pageIndex) ?: return@ifCurrentSession this
        val mediaIndex = page.media.indexOfFirst { media -> media.key == action.key && media.loadGeneration == action.loadGeneration }
        if (mediaIndex < 0) return@ifCurrentSession this
        val hadError = mediaError != null || page.media[mediaIndex].failure != null
        val fallback = action.ready && action.previewFallback
        val current = page.media[mediaIndex]
        val readied = if (current.ready == action.ready && current.showsPreviewFallback == fallback) this else copy(
            pages = pages.toMutableList().also { updated ->
                updated[pageIndex] = page.copy(media = page.media.toMutableList().also {
                    it[mediaIndex] = it[mediaIndex].copy(
                        ready = action.ready,
                        showsPreviewFallback = fallback,
                        failure = it[mediaIndex].failure.takeUnless { action.ready },
                    )
                })
            },
        )
        val keepsLookupError = fallback && page.resolution.status == ViewerResolutionStatus.FAILED
        when {
            !action.ready || currentMedia?.key != action.key -> readied
            keepsLookupError -> readied.keepingLookupError(readied.pages[pageIndex])
            page.standsInForFailedLookup -> readied
            else -> readied.resumingAfterError(hadError).copy(mediaError = null).channelMediaReady(action.key, nowMs)
        }
    }

private fun ViewerUiState.keepingLookupError(page: ViewerPageState): ViewerUiState {
    val lookupError = page.lookupError()
    return copy(mediaError = mediaError.takeIf { it == lookupError } ?: lookupError.takeIf { page.failedForGood })
}

private fun ViewerUiState.resumingAfterError(hadError: Boolean): ViewerUiState {
    if (!hadError || !controls.playback.available || controls.playback.playing || controls.playback.pausedByUser) return this
    return copy(controls = controls.copy(playback = controls.playback.copy(playing = true)))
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

    val page = updated.pages.firstOrNull { page -> page.post.id == action.postId } ?: return updated
    if (action.recoverable && page.showsOwnMedia) return updated
    return updated.copy(
        mediaError = page.lookupError(),
        controls = updated.controls.copy(
            playback = updated.controls.playback.copy(
                playing = action.recoverable && updated.controls.playback.playing,
            ),
        ),
    )
}

private fun ViewerPageState.lookupError(): ViewerMediaError {
    val key = selectedMedia?.key
    val message = resolution.message.orEmpty()
    return if (resolution.recoverable && key != null) {
        ViewerMediaError.Recoverable(mediaKey = key, message = message, retryCount = resolution.attempt)
    } else {
        ViewerMediaError.Fatal(mediaKey = key, message = message)
    }
}

private val ViewerPageState.failedForGood: Boolean
    get() = resolution.status == ViewerResolutionStatus.FAILED && !resolution.recoverable && !showsOwnMedia

private val ViewerPageState.showsOwnMedia: Boolean
    get() = selectedMedia?.let { it.ready && !it.showsPreviewFallback } == true && !standsInForFailedLookup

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
        showsPreviewFallback = false,
        failure = null,
    )
    val updatedMedia = page.media.toMutableList().also { media -> media[mediaIndex] = retriedMedia }
    val updatedPages = pages.toMutableList().also { currentPages ->
        currentPages[pageIndex] = page.copy(media = updatedMedia)
    }
    val retried = copy(
        pages = updatedPages,
        mediaError = null,
        controls = controls.copy(
            playback = controls.playback.copy(playing = controls.playback.available, pausedByUser = false),
        ),
    ).resumeAdvance()
    if (page.resolution.status == ViewerResolutionStatus.FAILED && page.resolution.recoverable) {
        return retried.requestResolution(session, page.post.id)
    }
    if (retriedMedia.ref.streams.isNotEmpty()) return ViewerReduction(retried)
    return ViewerReduction(retried, listOf(ViewerEffect.RetryMedia(session, recoverable.mediaKey)))
}
