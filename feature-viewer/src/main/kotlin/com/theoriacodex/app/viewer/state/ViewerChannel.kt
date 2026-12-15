package com.theoriacodex.app.viewer.state

internal const val VIEWER_CHANNEL_LOAD_MS = 30_000L
internal const val VIEWER_CHANNEL_WAIT_MS = 30_000L
internal const val VIEWER_CHANNEL_UNTIMED_MS = 120_000L
internal const val VIEWER_CHANNEL_STALL_SLACK_MS = 15_000L
internal const val VIEWER_CHANNEL_MAX_FAILURES = 5

internal fun viewerChannelNowMs(): Long = System.nanoTime() / 1_000_000L

enum class ViewerBlocker(val transient: Boolean) { HIDDEN(transient = false), TOUCHING(transient = true) }

data class ViewerSourceFacts(val canLoadMore: Boolean = false, val loading: Boolean = false, val pageFailed: Boolean = false) {
    val mayGrow: Boolean get() = (canLoadMore || loading) && !pageFailed
}

data class ViewerChannel(
    val startedAtMs: Long = 0L,
    val loadStartedAtMs: Long = 0L,
    val readyAtMs: Long? = null,
    val finishedAtMs: Long? = null,
    val skipsPost: Boolean = false,
    val failures: Int = 0,
    val paused: Boolean = false,
)

enum class ViewerDeadlineReason { NOT_READY, STILL, STALLED, UNTIMED, WAITED }

data class ViewerDeadline(val visit: Long, val atMs: Long, val reason: ViewerDeadlineReason)

internal val ViewerUiState.gateOpen: Boolean
    get() = blockers.isEmpty() && controls.panel == null && !overview.visible

internal fun ViewerUiState.channelDeadline(): ViewerDeadline? {
    if (!advancing || !advanceOpen || !advancesHere) return null
    val media = currentMedia ?: return null
    if (!controls.slideshow && !controls.playback.playing) return null
    channel.finishedAtMs?.let { return ViewerDeadline(visit, it + VIEWER_CHANNEL_WAIT_MS, ViewerDeadlineReason.WAITED) }
    if (!media.ready) return ViewerDeadline(visit, channel.loadStartedAtMs + VIEWER_CHANNEL_LOAD_MS, ViewerDeadlineReason.NOT_READY)
    val anchor = channel.readyAtMs ?: channel.startedAtMs
    if (!controls.playback.available || media.decodedStill) return ViewerDeadline(visit, anchor + VIEWER_SLIDESHOW_IMAGE_MS, ViewerDeadlineReason.STILL)
    if (!controls.playback.playing) return null
    val duration = media.durationMs ?: return ViewerDeadline(visit, anchor + VIEWER_CHANNEL_UNTIMED_MS, ViewerDeadlineReason.UNTIMED)
    val passes = (2 * duration / controls.playback.playbackRate).toLong().coerceAtLeast(VIEWER_SLIDESHOW_IMAGE_MS)
    return ViewerDeadline(visit, anchor + passes + VIEWER_CHANNEL_STALL_SLACK_MS, ViewerDeadlineReason.STALLED)
}

internal fun ViewerUiState.advanceDue(action: ViewerAction.AdvanceDue, nowMs: Long): ViewerUiState {
    if (action.visit != visit) return this
    val deadline = channelDeadline() ?: return this
    if (nowMs < deadline.atMs) return this
    return when (deadline.reason) {
        ViewerDeadlineReason.NOT_READY -> finishVisit(nowMs, failed = true, skipsPost = currentPage?.resolution?.status?.pending == true)
        ViewerDeadlineReason.STALLED -> finishVisit(nowMs, failed = true)
        ViewerDeadlineReason.STILL, ViewerDeadlineReason.UNTIMED -> finishVisit(nowMs, failed = false)
        ViewerDeadlineReason.WAITED -> endAdvance()
    }
}

internal fun ViewerUiState.completeChannelPlayback(action: ViewerAction.PlaybackCompleted, nowMs: Long): ViewerUiState {
    if (!controls.playback.playing) return this
    val replayed = if (action.looped) this else restartPlayback()
    if (currentMedia?.ready != true || !advanceOpen || channel.finishedAtMs != null) return replayed
    val anchor = channel.readyAtMs ?: channel.startedAtMs
    return if (nowMs < anchor + VIEWER_SLIDESHOW_IMAGE_MS) replayed else replayed.finishVisit(nowMs, failed = false)
}

internal fun ViewerUiState.channelMediaReady(key: ViewerMediaKey, nowMs: Long): ViewerUiState {
    if (!advancing || currentMedia?.key != key) return this
    val readied = if (channel.readyAtMs == null) copy(channel = channel.copy(readyAtMs = nowMs)) else this
    if (!controls.slideshow || readied.controls.playback.playing || !readied.controls.playback.available) return readied
    return readied.copy(controls = readied.controls.copy(playback = readied.controls.playback.copy(playing = true)))
}

internal fun ViewerUiState.stopChannel(): ViewerUiState =
    if (!controls.slideshow) this else copy(controls = controls.copy(slideshow = false, chromeVisible = true), blockers = lastingBlockers())

internal fun ViewerUiState.pauseAdvance(): ViewerUiState = when {
    controls.slideshow -> stopChannel()
    !controls.playback.available -> this
    else -> copy(channel = channel.copy(finishedAtMs = null, skipsPost = false, paused = true))
}

internal fun ViewerUiState.resumeAdvance(): ViewerUiState =
    if (!channel.paused) this else copy(channel = channel.copy(paused = false))

private fun ViewerUiState.holdAdvance(): ViewerUiState =
    if (controls.slideshow) stopChannel() else copy(controls = controls.copy(playNextHeld = true), channel = channel.copy(finishedAtMs = null))

private fun ViewerUiState.endAdvance(): ViewerUiState = if (controls.slideshow) stopChannel() else copy(
    controls = controls.copy(playback = controls.playback.copy(playing = false, completed = true)),
    channel = channel.copy(finishedAtMs = null),
)

private val ViewerUiState.advancesHere: Boolean
    get() = controls.slideshow || controls.playback.available

internal fun ViewerUiState.lastingBlockers(): Set<ViewerBlocker> = blockers.filterNotTo(mutableSetOf(), ViewerBlocker::transient)

internal fun ViewerUiState.settled(before: ViewerUiState, nowMs: Long): ViewerUiState {
    val settled = settling(before, nowMs)
    return if (settled.advancing || settled.blockers.none(ViewerBlocker::transient)) settled else settled.copy(blockers = settled.lastingBlockers())
}

private fun ViewerUiState.settling(before: ViewerUiState, nowMs: Long): ViewerUiState {
    var previous = before
    var state = consumingCurrent(before)
    repeat(2 * pages.size + 2) {
        val visited = state.visitedAfter(previous, nowMs)
        val settled = visited.settleChannel(nowMs)
        if (settled == visited) return visited
        previous = visited
        state = settled.consumingCurrent(visited)
    }
    return state.holdAdvance().visitedAfter(state, nowMs)
}

private fun ViewerUiState.visitedAfter(previous: ViewerUiState, nowMs: Long): ViewerUiState =
    if (previous.visitKey() == visitKey()) this else nextVisit(previous, nowMs)

private data class ViewerVisitKey(
    val session: ViewerSessionIdentity?,
    val media: ViewerMediaKey?,
    val generation: Long?,
    val channel: Boolean,
    val advancing: Boolean,
    val open: Boolean,
)

private fun ViewerUiState.visitKey() = ViewerVisitKey(
    session, currentMedia?.key, currentMedia?.loadGeneration, controls.slideshow, advancing, advancing && advanceOpen,
)

private fun ViewerUiState.nextVisit(before: ViewerUiState, nowMs: Long): ViewerUiState {
    val readyAtMs = nowMs.takeIf { currentMedia?.ready == true }
    val newSelection = before.session != session || before.currentMedia?.key != currentMedia?.key ||
        before.controls.slideshow != controls.slideshow || before.advancing != advancing
    val continues = before.advancing && advancing && before.session == session && channel.failures < VIEWER_CHANNEL_MAX_FAILURES
    val failures = if (continues) channel.failures else 0
    val next = if (newSelection) {
        ViewerChannel(startedAtMs = nowMs, loadStartedAtMs = nowMs, readyAtMs = readyAtMs, failures = failures)
    } else {
        channel.copy(startedAtMs = nowMs, readyAtMs = readyAtMs, finishedAtMs = null, skipsPost = false)
    }
    return copy(visit = maxOf(visit, before.visit) + 1L, channel = next)
}

private fun ViewerUiState.settleChannel(nowMs: Long): ViewerUiState {
    if (!advancing || !advancesHere) return this
    if (currentMedia == null) return stopChannel()
    if (!advanceOpen) return this
    if (channel.finishedAtMs == null) {
        val resolutionFailed = currentPage?.resolution?.status == ViewerResolutionStatus.FAILED
        val failed = mediaError != null ||
            resolutionFailed && currentPage?.resolution?.recoverable == false && currentMedia?.ready != true
        return if (failed) finishVisit(nowMs, failed = true, skipsPost = resolutionFailed || mediaError?.mediaKey == null) else this
    }
    if (channel.failures >= VIEWER_CHANNEL_MAX_FAILURES) return holdAdvance()
    advanceInQueue(skipsPost = channel.skipsPost)?.let { return it.state }
    return if (source.mayGrow) this else endAdvance()
}

private fun ViewerUiState.finishVisit(nowMs: Long, failed: Boolean, skipsPost: Boolean = false): ViewerUiState = copy(
    channel = channel.copy(
        finishedAtMs = nowMs,
        skipsPost = skipsPost,
        failures = if (failed) channel.failures + 1 else 0,
    ),
)
