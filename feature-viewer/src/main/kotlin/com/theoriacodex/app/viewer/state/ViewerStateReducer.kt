package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.media.postMediaIsPreviewStandIn
import com.theoriacodex.app.media.PostMediaKind
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.newViewerPosts
import com.theoriacodex.app.viewer.viewerOverviewAvailable
import com.theoriacodex.app.viewer.viewerPageLocation
import com.theoriacodex.app.media.isAnimatedImageMediaRef
import com.theoriacodex.app.media.isGifMediaRef
import com.theoriacodex.app.media.isPixivUgoiraMedia
import com.theoriacodex.app.media.mediaKind
import com.theoriacodex.app.media.postMediaItems
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

fun createViewerUiState(
    session: ViewerSessionIdentity,
    posts: List<Post>,
    initialPageIndex: Int = 0,
    requiresResolution: (Post) -> Boolean = { false },
    initialMediaIndices: Map<PostId, Int> = emptyMap(),
    series: ViewerSeries? = null,
): ViewerUiState {
    val pages = posts.map { post -> post.toNewViewerPageState(requiresResolution, initialMediaIndices) }
    val currentPageIndex = initialPageIndex.coerceInPages(pages)
    val currentPage = pages.getOrNull(currentPageIndex)
    return ViewerUiState(
        session = session,
        series = series,
        pages = pages,
        stream = posts.map { it.id }.distinct(),
        currentPageIndex = currentPageIndex,
        controls = ViewerControlsState(
            playback = playbackControlsFor(currentPage?.selectedMedia),
        ),
        overview = overviewFor(currentPage, series),
    )
}

private fun Post.toNewViewerPageState(
    requiresResolution: (Post) -> Boolean,
    initialMediaIndices: Map<PostId, Int>,
): ViewerPageState {
    val requested = initialMediaIndices[id] ?: 0
    val resolves = requiresResolution(this)
    val page = toViewerPageState(
        selectedMediaIndex = requested,
        resolution = ViewerResolutionState(
            status = if (resolves) ViewerResolutionStatus.IDLE else ViewerResolutionStatus.NOT_REQUIRED,
        ),
    )
    return if (resolves && requested > page.media.lastIndex) page.copy(pendingMediaIndex = requested) else page
}

fun Post.toViewerPageState(
    selectedMediaIndex: Int = 0,
    resolution: ViewerResolutionState = ViewerResolutionState(),
): ViewerPageState {
    val mappedMedia = postMediaItems(this).mapIndexed { index, ref ->
        ref.toViewerMediaState(post = this, mediaIndex = index)
    }
    val safeMediaIndex = selectedMediaIndex.coerceInMedia(mappedMedia)
    return ViewerPageState(
        post = copy(
            media = media.toList(),
            canonicalTags = canonicalTags.toList(),
            rawTags = rawTags.toList(),
            taxonomy = taxonomy.toList(),
            creatorProfiles = creatorProfiles.toList(),
        ),
        media = mappedMedia,
        selectedMediaIndex = safeMediaIndex,
        pendingMediaIndex = selectedMediaIndex.takeIf {
            it > mappedMedia.lastIndex && resolution.status != ViewerResolutionStatus.NOT_REQUIRED &&
                resolution.status != ViewerResolutionStatus.RESOLVED
        },
        resolution = resolution,
    )
}

fun ImageRef.toViewerMediaState(post: Post, mediaIndex: Int): ViewerMediaState {
    val kind = viewerMediaKind(post, this)
    return ViewerMediaState(
        key = ViewerMediaKey(postId = post.id, mediaIndex = mediaIndex),
        ref = copy(progressiveUrls = progressiveUrls.toList()),
        kind = kind,
        displayLocation = viewerPageLocation(post, this, kind),
    )
}

internal fun viewerMediaKind(post: Post, media: ImageRef): ViewerMediaKind {
    if (isPixivUgoiraMedia(post, media)) return ViewerMediaKind.UGOIRA
    return when (mediaKind(media)) {
        PostMediaKind.VIDEO -> ViewerMediaKind.VIDEO
        PostMediaKind.UGOIRA -> ViewerMediaKind.UGOIRA
        PostMediaKind.UNKNOWN -> ViewerMediaKind.UNKNOWN
        PostMediaKind.IMAGE -> when {
            isGifMediaRef(media) -> ViewerMediaKind.GIF
            isAnimatedImageMediaRef(media) && media.isWebP() -> ViewerMediaKind.ANIMATED_WEBP
            isAnimatedImageMediaRef(media) -> ViewerMediaKind.ANIMATED_IMAGE
            else -> ViewerMediaKind.IMAGE
        }
    }
}

fun reduceViewerState(state: ViewerUiState, action: ViewerAction, nowMs: Long = 0L, chromeVisible: Boolean = true): ViewerReduction {
    val reduction = reduceViewerAction(state, action, nowMs, chromeVisible)
    val clip = reduction.state.controls.clip
    val clipped = if (clip == null || clip.mediaKey == reduction.state.currentMedia?.key) reduction.state else
        reduction.state.copy(controls = reduction.state.controls.copy(clip = null))
    val settled = clipped.settled(state, nowMs)
    val consumed = clipped.queue.entries.map { it.id } - settled.queue.entries.mapTo(mutableSetOf()) { it.id }
    val session = settled.session
    if (consumed.isEmpty() || session == null) return reduction.copy(state = settled)
    return reduction.copy(state = settled, effects = reduction.effects + ViewerEffect.ConsumeQueue(session, consumed))
}

private fun reduceViewerAction(state: ViewerUiState, action: ViewerAction, nowMs: Long, chromeVisible: Boolean): ViewerReduction {
    if (action is ViewerAction.ReplaceSession) return state.replaceSession(action)
    if (action is ViewerAction.SetBlocker) return state.reduceChannelAction(action, nowMs)

    val session = state.session ?: return ViewerReduction(state)
    return when (action) {
        is ViewerAction.ReplaceSession -> error("Handled above")
        is ViewerAction.AppendPosts -> state.ifCurrentSession(action.session) { appendPosts(action) }
        is ViewerAction.IncludeRelatedPosts -> state.ifCurrentSession(action.session) { includeRelatedPosts(action) }
        is ViewerAction.SelectPage, is ViewerAction.SelectMedia, is ViewerAction.Navigate -> state.movedByUser(state.moveTo(action))
        ViewerAction.ToggleChrome -> ViewerReduction(if (chromeVisible) state.closingChromePanel() else state)
        is ViewerAction.SetChromeVisible -> ViewerReduction(if (chromeVisible && !action.visible) state.closingChromePanel() else state)
        is ViewerAction.SetOverviewVisible -> state.setOverviewVisible(action.visible)
        is ViewerAction.ReadThrough -> state.ifCurrentSession(action.session) { recordReadThrough(action, nowMs) }
        is ViewerAction.ShowPanel -> ViewerReduction(state.showPanel(action.panel))
        is ViewerAction.HidePanel -> ViewerReduction(state.hidePanel(action.panel))
        is ViewerAction.SetPlaybackMode -> state.withControls(state.controls.copy(playbackMode = action.mode))
        is ViewerAction.PlaybackCompleted -> state.completePlayback(action, nowMs)
        is ViewerAction.ChannelAction -> state.reduceChannelAction(action, nowMs)
        ViewerAction.Play -> ViewerReduction(state.setPlaying(true).resumeAdvance())
        ViewerAction.Pause -> ViewerReduction(state.setPlaying(false).pauseAdvance())
        ViewerAction.TogglePlayback -> ViewerReduction(
            if (state.controls.playback.playing) state.setPlaying(false).pauseAdvance() else state.setPlaying(true).resumeAdvance(),
        )
        ViewerAction.RestartPlayback -> ViewerReduction(state.restartPlayback())
        is ViewerAction.SetPlaybackRate -> ViewerReduction(state.setPlaybackRate(action.rate))
        is ViewerAction.ChooseStream,
        is ViewerAction.FallBackToStream,
        is ViewerAction.ChooseSubtitle,
        is ViewerAction.ChooseAudio,
        is ViewerAction.AdjustSubtitleDelay,
        is ViewerAction.SetLocked,
        ViewerAction.ToggleFillScreen -> ViewerReduction(state.reduceEpisodeAction(action))
        is ViewerAction.Clip -> state.reduceClipAction(session, action)
        is ViewerAction.RequestPageResolution -> state.requestResolution(session, action.postId)
        is ViewerAction.ResolutionCancelled,
        is ViewerAction.ResolutionStarted,
        is ViewerAction.ResolutionCompleted,
        is ViewerAction.ResolutionFailed -> state.reduceResolution(action)
        is ViewerAction.QueuePrefetch -> ViewerReduction(state)
        is ViewerAction.MediaFailed -> state.reduceMediaFailed(action)
        is ViewerAction.MediaReady -> state.reduceMediaReady(action, nowMs)
        ViewerAction.RetryMedia -> state.retryMedia(session)
        ViewerAction.Save -> state.currentPageEffect { page, _ ->
            ViewerEffect.SavePost(session = session, postId = page.post.id)
        }
        ViewerAction.Download -> state.currentPageEffect { page, media ->
            ViewerEffect.DownloadMedia(session = session, postId = page.post.id, mediaKey = media.key)
        }
        ViewerAction.ToggleLike -> state.currentPageEffect { page, _ ->
            ViewerEffect.SetLiked(session = session, postId = page.post.id)
        }
        is ViewerAction.OpenCreator -> ViewerReduction(state, listOf(ViewerEffect.OpenCreatorProfile(session, action.creator)))
        is ViewerAction.IncludeTag -> state.reduceIncludeTag(session, action)
        is ViewerAction.ExcludeTag -> state.reduceExcludeTag(session, action)
        ViewerAction.LoadMore -> ViewerReduction(state, listOf(ViewerEffect.LoadMore(session)))
        ViewerAction.PrepareDismiss -> ViewerReduction(state.prepareDismiss())
        ViewerAction.Dismiss -> ViewerReduction(state, listOf(ViewerEffect.Dismiss(session)))
    }
}

private fun ViewerUiState.reduceChannelAction(action: ViewerAction.ChannelAction, nowMs: Long): ViewerReduction = when (action) {
    is ViewerAction.DurationKnown -> ifCurrentSession(action.session) { withMedia(action.key, action.loadGeneration) { it.copy(durationMs = action.durationMs) } }
    is ViewerAction.DecodedShape -> ifCurrentSession(action.session) { withMedia(action.key, action.loadGeneration) { it.copy(shape = action.shape) } }
    is ViewerAction.DecodedStill -> ifCurrentSession(action.session) { withMedia(action.key, action.loadGeneration) { it.copy(decodedStill = true) } }
    is ViewerAction.AdvanceDue -> ViewerReduction(advanceDue(action, nowMs))
    is ViewerAction.SetBlocker -> ViewerReduction(copy(blockers = if (action.active) blockers + action.blocker else blockers - action.blocker))
    is ViewerAction.SourceChanged -> ifCurrentSession(action.session) { copy(source = action.facts) }
    is ViewerAction.QueueChanged -> ViewerReduction(queueChanged(action.entries, newQueuePages(action)))
    is ViewerAction.SetSlideshow -> ViewerReduction(setSlideshow(action.running))
}

private fun ViewerUiState.reduceClipAction(session: ViewerSessionIdentity, action: ViewerAction.Clip): ViewerReduction {
    val clip = controls.clip
    return when (action) {
        ViewerAction.StartClip -> {
            val media = currentMedia?.takeIf { series is ViewerSeries.Watching && it.ref.streams.isNotEmpty() } ?: return ViewerReduction(this)
            ViewerReduction(copy(controls = controls.copy(
                clip = ViewerClipState(media.key),
                panel = controls.panelOutsideChrome(),
            )).setPlaying(true))
        }
        is ViewerAction.SetClipRange -> if (clip == null) ViewerReduction(this) else withControls(controls.copy(clip = clip.copy(range = action.range)))
        ViewerAction.CancelClip -> withControls(controls.copy(clip = null))
        is ViewerAction.SaveClip -> {
            val range = clip?.range ?: return ViewerReduction(this)
            ViewerReduction(copy(controls = controls.copy(clip = null)),
                listOf(ViewerEffect.ClipEpisode(session, clip.mediaKey, range, action.tracks)))
        }
    }
}

private fun ViewerUiState.withControls(controls: ViewerControlsState): ViewerReduction =
    ViewerReduction(copy(controls = controls))

private fun ViewerUiState.reduceEpisodeAction(action: ViewerAction): ViewerUiState = when (action) {
    is ViewerAction.ChooseStream -> chooseStream(action.label)
    is ViewerAction.FallBackToStream -> copy(controls = controls.copy(
        episode = controls.episode.let { it.copy(episodeStreams = it.episodeStreams + (action.media to ViewerEpisodeStream(action.label, pickedByHand = false))) },
    ))
    is ViewerAction.ChooseSubtitle -> chooseEpisodeTracks { copy(subtitle = action.choice) }
    is ViewerAction.ChooseAudio -> chooseEpisodeTracks { copy(audioLabel = action.label) }
    is ViewerAction.AdjustSubtitleDelay -> copy(controls = controls.copy(
        episode = controls.episode.copy(subtitleDelayMs = action.adjustment.delay(controls.episode.subtitleDelayMs)),
    ))
    is ViewerAction.SetLocked -> setLocked(action.locked)
    ViewerAction.ToggleFillScreen -> if (series is ViewerSeries.Watching) {
        copy(controls = controls.copy(fillScreen = !controls.fillScreen))
    } else this
    else -> error("Not an episode action: $action")
}

private fun ViewerUiState.chooseEpisodeTracks(change: ViewerEpisodeChoice.() -> ViewerEpisodeChoice): ViewerUiState =
    copy(controls = controls.copy(episode = controls.episode.change(), panel = controls.panel?.takeUnless(ViewerPanel::inChrome)))

private fun ViewerUiState.setLocked(locked: Boolean): ViewerUiState {
    if (locked && series !is ViewerSeries.Watching) return this
    return if (locked) {
        copy(controls = controls.copy(locked = true, panel = controls.panelOutsideChrome()))
    } else {
        copy(controls = controls.copy(locked = false))
    }
}

private fun ViewerUiState.chooseStream(label: String): ViewerUiState {
    val picked = currentMedia?.key?.let { mapOf(it to ViewerEpisodeStream(label, pickedByHand = true)) }.orEmpty()
    val chosen = chooseEpisodeTracks { copy(streamLabel = label, episodeStreams = picked) }
    val failedHere = mediaError != null && mediaError.mediaKey.let { it == null || it == currentMedia?.key }
    return chosen.withoutCurrentFailure().copy(
        mediaError = mediaError.takeUnless { failedHere },
        controls = chosen.controls.copy(
            playback = chosen.controls.playback.copy(
                playing = chosen.controls.playback.available,
                pausedByUser = false,
            ),
        ),
    )
}

private fun ViewerUiState.replaceSession(action: ViewerAction.ReplaceSession): ViewerReduction {
    val continues = session == action.session
    val replacement = createViewerUiState(
        session = action.session,
        posts = action.posts,
        initialPageIndex = action.initialPageIndex,
        requiresResolution = { post -> post.id in action.resolutionRequiredPostIds },
        series = action.series,
        initialMediaIndices = action.initialMediaIndices + if (continues) pages.associate { it.post.id to it.targetMediaIndex } else emptyMap(),
    )
    return ViewerReduction(if (continues) replacement.continuing(this, action) else replacement.starting(this, action))
}

private fun ViewerUiState.continuing(previous: ViewerUiState, action: ViewerAction.ReplaceSession): ViewerUiState {
    val watching = action.series is ViewerSeries.Watching
    val carried = previous.controls
    return copy(
        controls = controls.copy(
            playbackMode = carried.playbackMode, slideshow = carried.slideshow,
            locked = carried.locked && watching, fillScreen = carried.fillScreen && watching, episode = carried.episode,
        ),
        related = previous.related.copy(extraPostIds = previous.related.extraPostIds - stream.toSet()),
        visit = previous.visit, blockers = previous.blockers,
        channel = previous.channel, source = previous.source, queue = ViewerQueueState(), closing = previous.closing,
    )
}

private fun ViewerUiState.starting(previous: ViewerUiState, action: ViewerAction.ReplaceSession): ViewerUiState {
    val started = copy(
        controls = controls.copy(
            playbackMode = previous.controls.playbackMode, slideshow = false,
            locked = false, fillScreen = false, episode = ViewerEpisodeChoice(),
        ),
        related = ViewerRelatedBranch(), visit = previous.visit, blockers = previous.blockers,
        channel = ViewerChannel(), source = ViewerSourceFacts(), queue = ViewerQueueState(),
    )
    return if (action.startsChannel && action.series == null) started.setSlideshow(true) else started
}

private fun ViewerUiState.appendPosts(action: ViewerAction.AppendPosts): ViewerUiState {
    val added = newViewerPosts(pages.map { it.post.id }, action.posts)
    val joined = newViewerPosts(stream, action.posts).map { it.id }
    val joinedIds = joined.toSet()
    val shownIds = queue.shown.toSet()
    return copy(
        pages = pages + added.map { post -> post.toNewViewerPageState({ it.id in action.resolutionRequiredPostIds }, action.initialMediaIndices) },
        stream = stream + joined,
        queue = queue.copy(
            shown = if (queue.shown.isEmpty()) queue.shown else queue.shown + joined.filterNot { it in shownIds },
            extraPostIds = queue.extraPostIds - joinedIds,
        ),
        related = related.copy(extraPostIds = related.extraPostIds - joinedIds),
    )
}

private fun ViewerUiState.includeRelatedPosts(action: ViewerAction.IncludeRelatedPosts): ViewerUiState {
    val streamIds = stream.toSet()
    val navigation = related.navigation
    val (seedAnchor, prefix) = when (val seed = action.seedId) {
        in queue.extraPostIds -> queueAnchor(seed) to listOf(seed)
        in streamIds -> seed to emptyList()
        else -> null to navigation?.postIds.orEmpty().let { ids -> ids.take(ids.indexOf(seed) + 1) }
    }
    val anchor = seedAnchor ?: navigation?.anchor ?: return this
    val openedOn = action.seedId.takeIf { it in streamIds || it in queue.extraPostIds } ?: navigation?.openedOn ?: anchor
    val branchIds = (prefix + action.posts.map { it.id }).filterNot { it == anchor }.distinct()
    val added = newViewerPosts(pages.map { it.post.id }, action.posts)
    return copy(
        pages = pages + added.map { post ->
            post.toNewViewerPageState({ it.id in action.resolutionRequiredPostIds }, action.initialMediaIndices)
        },
        related = ViewerRelatedBranch(
            navigation = ViewerRelatedNavigation(anchor, branchIds, openedOn),
            extraPostIds = related.extraPostIds + added.map { it.id },
        ),
        queue = queue.copy(shown = queue.shown - related.extraPostIds),
    )
}

private fun ViewerUiState.setOverviewVisible(visible: Boolean): ViewerReduction =
    ViewerReduction(
        this.copy(
            controls = controls.copy(panel = controls.panelOutsideChrome()),
            overview = this.overview.copy(
                visible = visible && this.overview.available,
            ),
        ),
    )

private fun ViewerUiState.showPanel(panel: ViewerPanel): ViewerUiState {
    if (panel == ViewerPanel.PLAYBACK_SETTINGS && !controls.playback.available) return hidePanel(panel)
    return copy(controls = controls.copy(panel = panel))
}

private fun ViewerUiState.hidePanel(panel: ViewerPanel): ViewerUiState =
    if (controls.panel == panel) copy(controls = controls.copy(panel = null)) else this

private fun ViewerControlsState.panelOutsideChrome(): ViewerPanel? = panel?.takeUnless(ViewerPanel::inChrome)

private fun ViewerUiState.reduceResolution(action: ViewerAction): ViewerReduction = when (action) {
    is ViewerAction.ResolutionCancelled -> this.ifCurrentSession(action.session) {
        updateResolution(action.postId) { it.takeIf { it.status == ViewerResolutionStatus.RESOLVED } ?: it.copy(status = ViewerResolutionStatus.IDLE) }
    }
    is ViewerAction.ResolutionStarted -> this.reduceResolutionStarted(action)
    is ViewerAction.ResolutionCompleted -> this.ifCurrentSession(action.session) {
        replaceResolvedPost(action.post, action.resolvedAtMs, action.recovered)
    }
    is ViewerAction.ResolutionFailed -> this.ifCurrentSession(action.session) {
        resolutionFailed(action)
    }
    else -> error("Not a resolution action: $action")
}

private fun ViewerUiState.reduceResolutionStarted(action: ViewerAction.ResolutionStarted): ViewerReduction =
    this.ifCurrentSession(action.session) {
        updateResolution(action.postId) { current ->
            current.copy(
                status = ViewerResolutionStatus.RESOLVING,
                attempt = current.attempt + 1,
                message = null,
            )
        }
    }

private fun ViewerUiState.newQueuePages(action: ViewerAction.QueueChanged): List<ViewerPageState> {
    val known = pages.mapTo(mutableSetOf()) { it.post.id }
    return action.entries.map { it.post }.filter { it.id !in known }.distinctBy { it.id }
        .map { post -> post.toNewViewerPageState({ it.id in action.resolutionRequiredPostIds }, emptyMap()) }
}

internal fun ViewerUiState.withMedia(key: ViewerMediaKey, generation: Long, update: (ViewerMediaState) -> ViewerMediaState): ViewerUiState {
    val pageIndex = pages.indexOfFirst { page -> page.post.id == key.postId }
    val page = pages.getOrNull(pageIndex) ?: return this
    val mediaIndex = page.media.indexOfFirst { media -> media.key == key && media.loadGeneration == generation }
    if (mediaIndex < 0) return this
    val media = page.media.toMutableList().also { it[mediaIndex] = update(it[mediaIndex]) }
    return copy(pages = pages.toMutableList().also { it[pageIndex] = page.copy(media = media) })
}

private fun ViewerUiState.reduceIncludeTag(session: ViewerSessionIdentity, action: ViewerAction.IncludeTag): ViewerReduction =
    this.currentPageEffect { page, _ ->
        ViewerEffect.ApplyTag(
            session = session,
            postId = page.post.id,
            term = action.term,
            excluded = false,
        )
    }

private fun ViewerUiState.reduceExcludeTag(session: ViewerSessionIdentity, action: ViewerAction.ExcludeTag): ViewerReduction =
    this.currentPageEffect { page, _ ->
        ViewerEffect.ApplyTag(
            session = session,
            postId = page.post.id,
            term = action.term,
            excluded = true,
        )
    }

private fun ViewerUiState.selectPage(pageIndex: Int): ViewerReduction {
    val target = pageIndex.coerceInPages(pages)
    val page = pages.getOrNull(target)
    return ViewerReduction(
        copy(
            currentPageIndex = target,
            controls = controls.copy(
                panel = null,
                playback = playbackControlsFor(
                    media = page?.selectedMedia,
                    playbackRate = controls.playback.playbackRate,
                ),
            ),
            overview = overviewFor(page, series),
        ).showingSelectedOutcome(),
    )
}

private fun ViewerUiState.navigate(pageIndex: Int, mediaIndex: Int): ViewerReduction {
    val onPage = if (pageIndex.coerceInPages(pages) == currentPageIndex) this else selectPage(pageIndex).state
    return onPage.selectMedia(mediaIndex)
}

private fun ViewerUiState.selectMedia(mediaIndex: Int): ViewerReduction {
    val page = currentPage ?: return ViewerReduction(this)
    val selected = mediaIndex.coerceInMedia(page.media)
    val updatedPage = page.copy(
        selectedMediaIndex = selected,
        readThrough = page.readThrough.takeIf { selected == page.selectedMediaIndex },
        pendingMediaIndex = mediaIndex.takeIf {
            it > page.media.lastIndex && page.resolution.status != ViewerResolutionStatus.NOT_REQUIRED &&
                page.resolution.status != ViewerResolutionStatus.RESOLVED
        },
    )
    val updatedPages = pages.toMutableList().also { values -> values[currentPageIndex] = updatedPage }
    return ViewerReduction(
        copy(
            pages = updatedPages,
            controls = controls.copy(
                panel = controls.panelOutsideChrome(),
                playback = playbackControlsFor(
                    media = updatedPage.selectedMedia,
                    playbackRate = controls.playback.playbackRate,
                ),
            ),
            overview = overviewFor(updatedPage, series),
        ).showingSelectedOutcome(),
    )
}

private fun ViewerUiState.closingChromePanel(): ViewerUiState =
    if (controls.panel?.inChrome == true) copy(controls = controls.copy(panel = null)) else this

private fun ViewerUiState.completePlayback(action: ViewerAction.PlaybackCompleted, nowMs: Long): ViewerReduction {
    if (session != action.session || currentMedia?.key != action.key ||
        currentMedia?.loadGeneration != action.loadGeneration || loopsPlayback || controls.clip != null) return ViewerReduction(this)
    if (advancing) return ViewerReduction(completeChannelPlayback(action, nowMs))
    if (!controls.playback.playing) return ViewerReduction(this)
    if (controls.playbackMode == ViewerPlaybackMode.NEXT) advanceInQueue()?.let { return it }
    if (action.looped) return ViewerReduction(this)
    return ViewerReduction(copy(controls = controls.copy(playback = controls.playback.copy(playing = false, completed = true))))
}

private fun ViewerUiState.moveTo(action: ViewerAction): ViewerReduction = when (action) {
    is ViewerAction.SelectPage -> selectPage(action.pageIndex)
    is ViewerAction.SelectMedia -> selectMedia(action.mediaIndex)
    is ViewerAction.Navigate -> navigate(action.pageIndex, action.mediaIndex)
    else -> ViewerReduction(this)
}

private fun ViewerUiState.movedByUser(moved: ViewerReduction): ViewerReduction {
    val positions = listOf(this, moved.state).firstNotNullOfOrNull { order ->
        val from = queuePosition(order) ?: return@firstNotNullOfOrNull null
        val to = moved.state.queuePosition(order) ?: return@firstNotNullOfOrNull null
        from to to
    } ?: return moved
    val order = compareValuesBy(positions.first, positions.second, { it.first }, { it.second })
    val held = when {
        order > 0 -> true
        order < 0 -> false
        else -> return moved
    }
    val state = moved.state
    val released = !held && state.controls.playNextHeld
    return moved.copy(state = state.copy(
        controls = state.controls.copy(playNextHeld = held),
        channel = if (released) state.channel.copy(failures = 0) else state.channel,
    ))
}

private fun ViewerUiState.queuePosition(order: ViewerUiState): Pair<Int, Int>? {
    val index = com.theoriacodex.app.viewer.viewerPostNavigation(order).sourceIndices.indexOf(currentPageIndex).takeIf { it >= 0 } ?: return null
    return index to (currentPage?.selectedMediaIndex ?: 0)
}

internal fun ViewerUiState.advanceInQueue(skipsPost: Boolean = false): ViewerReduction? {
    val page = currentPage ?: return null
    if (!skipsPost && page.readThroughIndex < page.media.lastIndex) return selectMedia(page.readThroughIndex + 1)
    val navigation = com.theoriacodex.app.viewer.viewerPostNavigation(this)
    val nextIndex = navigation.sourceIndices.getOrNull(navigation.currentIndex + 1) ?: return null
    return selectPage(nextIndex).state.selectMedia(0)
}

private fun ViewerUiState.setSlideshow(running: Boolean): ViewerUiState {
    if (!running) return stopChannel()
    if (controls.slideshow) return this
    val started = restartPlayback()
    return started.copy(controls = started.controls.copy(
        slideshow = true, panel = started.controls.panelOutsideChrome(), playNextHeld = false,
    ), blockers = lastingBlockers())
}

internal fun ViewerUiState.setPlaying(playing: Boolean): ViewerUiState {
    if (!controls.playback.available) return this
    if (playing && controls.playback.completed) return restartPlayback()
    return copy(
        controls = controls.copy(
            playback = controls.playback.copy(playing = playing, pausedByUser = !playing),
        ),
    )
}

internal fun ViewerUiState.restartPlayback(): ViewerUiState {
    val playback = controls.playback
    if (!playback.available) return this
    return copy(
        controls = controls.copy(
            playback = playback.copy(
                playing = true,
                restartRequest = playback.restartRequest + 1L,
                completed = false,
                pausedByUser = false,
            ),
        ),
    ).resumeAdvance()
}

private fun ViewerUiState.setPlaybackRate(rate: Float): ViewerUiState {
    if (!controls.playback.available || rate <= 0f) return this
    return copy(
        controls = controls.copy(playback = controls.playback.copy(playbackRate = rate)),
    )
}

internal fun ViewerUiState.requestResolution(session: ViewerSessionIdentity, postId: PostId?): ViewerReduction {
    val page = pages.firstOrNull { it.post.id == postId } ?: return ViewerReduction(this)
    if (page.resolution.status !in setOf(ViewerResolutionStatus.IDLE, ViewerResolutionStatus.FAILED)) {
        return ViewerReduction(this)
    }
    val updated = updateResolution(page.post.id) { current ->
        current.copy(
            status = ViewerResolutionStatus.REQUESTED,
            message = null,
            recoverable = true,
        )
    }
    return ViewerReduction(
        state = updated,
        effects = listOf(ViewerEffect.ResolvePost(session, page.post.id)),
    )
}

private fun ViewerUiState.recordReadThrough(action: ViewerAction.ReadThrough, nowMs: Long): ViewerUiState {
    val recorded = copy(
        pages = pages.map { page ->
            val further = action.read.selected == page.selectedMediaIndex && action.read.last in page.readThroughIndex + 1..page.media.lastIndex
            if (page.post.id == action.postId && further) page.copy(readThrough = action.read) else page
        },
    )
    if (recorded.currentPage?.readThrough == currentPage?.readThrough) return recorded
    return recorded.copy(channel = channel.copy(readyAtMs = nowMs))
}

private fun ViewerUiState.replaceResolvedPost(post: Post, resolvedAtMs: Long?, recovered: Boolean): ViewerUiState {
    val pageIndex = pages.indexOfFirst { page -> page.post.id == post.id }
    if (pageIndex < 0) return this
    val previous = pages[pageIndex]
    val fresh = post.toViewerPageState(
        selectedMediaIndex = previous.targetMediaIndex,
        resolution = previous.resolution.copy(
            status = ViewerResolutionStatus.RESOLVED,
            message = null,
            recoverable = true,
            resolvedAtMs = resolvedAtMs,
        ),
    )
    val reloads = previous.hasPendingChapterPages(series)
    val resolved = if (reloads) fresh else fresh.withPageFacts(previous)
    if (previous.receivesLateStreams(resolved, recovered)) return withLateStreams(pageIndex, previous, resolved)
    val replacement = when {
        recovered -> resolved.withLoadGenerationsAfter(previous, step = 0L)
        reloads -> resolved.withLoadGenerationsAfter(previous, step = 1L)
        else -> resolved
    }
    val updatedPages = pages.toMutableList().also { values -> values[pageIndex] = replacement }
    if (pageIndex != currentPageIndex) return copy(pages = updatedPages)
    val selected = replacement.selectedMedia
    val sameFile = !reloads && selected != null && previous.selectedMedia?.let(selected::loadsSameFileAs) == true
    val playback = playbackControlsFor(media = selected, playbackRate = controls.playback.playbackRate)
    return copy(
        pages = updatedPages,
        controls = controls.copy(
            playback = when {
                sameFile && mediaError == selected.failure -> controls.playback
                recovered && playback.available -> controls.playback.copy(available = true)
                else -> playback
            },
        ),
        overview = overviewFor(replacement, series, visible = overview.visible),
        mediaError = selected?.failure,
        channel = if (sameFile) channel else channel.copy(readyAtMs = null),
    )
}

private fun ViewerPageState.withPageFacts(previous: ViewerPageState): ViewerPageState {
    val standIn = previous.hasPendingGalleryMedia() || postMediaIsPreviewStandIn(previous.post)
    val shown = previous.media.associateBy { it.key }
    fun keepsFile(media: ViewerMediaState) = shown[media.key]?.let(media::loadsSameFileAs) == true
    return copy(
        readThrough = previous.readThrough?.takeIf { read ->
            read.last <= media.lastIndex && (!standIn || media.subList(read.selected, read.last + 1).all(::keepsFile))
        },
        media = media.map { media ->
            val before = shown[media.key]
            when {
                before == null -> media
                keepsFile(media) -> before.copy(ref = media.ref, displayLocation = media.displayLocation)
                standIn -> media
                else -> media.copy(shape = before.shape, everFailed = before.everFailed)
            }
        },
    )
}

private fun ViewerMediaState.loadsSameFileAs(other: ViewerMediaState): Boolean = key == other.key && kind == other.kind && when (kind) {
    ViewerMediaKind.UGOIRA -> true
    ViewerMediaKind.VIDEO -> ref.url == other.ref.url && ref.localPath == other.ref.localPath && ref.streams == other.ref.streams
    else -> displayLocation == other.displayLocation
}

private fun ViewerPageState.withLoadGenerationsAfter(previous: ViewerPageState, step: Long): ViewerPageState = copy(
    media = media.map { media ->
        previous.media.firstOrNull { it.key == media.key }?.let { media.copy(loadGeneration = it.loadGeneration + step) } ?: media
    },
)

internal fun ViewerUiState.updateResolution(
    postId: PostId,
    update: (ViewerResolutionState) -> ViewerResolutionState,
): ViewerUiState {
    val pageIndex = pages.indexOfFirst { page -> page.post.id == postId }
    if (pageIndex < 0) return this
    val updatedPages = pages.toMutableList()
    val page = updatedPages[pageIndex]
    updatedPages[pageIndex] = page.copy(resolution = update(page.resolution))
    return copy(pages = updatedPages)
}

private inline fun ViewerUiState.currentPageEffect(
    effect: (ViewerPageState, ViewerMediaState) -> ViewerEffect,
): ViewerReduction {
    val page = currentPage ?: return ViewerReduction(this)
    val media = page.selectedMedia ?: return ViewerReduction(this)
    return ViewerReduction(this, listOf(effect(page, media)))
}

internal inline fun ViewerUiState.ifCurrentSession(
    eventSession: ViewerSessionIdentity,
    update: ViewerUiState.() -> ViewerUiState,
): ViewerReduction {
    return if (eventSession == session) ViewerReduction(update()) else ViewerReduction(this)
}

private fun playbackControlsFor(
    media: ViewerMediaState?,
    playbackRate: Float = 1f,
): ViewerPlaybackControlsState {
    val available = when (media?.kind) {
        ViewerMediaKind.ANIMATED_WEBP,
        ViewerMediaKind.VIDEO,
        ViewerMediaKind.GIF,
        ViewerMediaKind.ANIMATED_IMAGE,
        ViewerMediaKind.UGOIRA,
        -> true
        ViewerMediaKind.IMAGE,
        ViewerMediaKind.UNKNOWN,
        null,
        -> false
    }
    return ViewerPlaybackControlsState(
        available = available,
        playing = available,
        playbackRate = playbackRate,
    )
}

private fun overviewFor(
    page: ViewerPageState?,
    series: ViewerSeries?,
    visible: Boolean = false,
): ViewerOverviewState {
    val available = viewerOverviewAvailable(page, series)
    return ViewerOverviewState(visible = visible && available, available = available)
}

private fun ImageRef.isWebP(): Boolean {
    if (mime?.substringBefore(';')?.trim()?.equals("image/webp", ignoreCase = true) == true) return true
    return buildList {
        localPath?.let(::add)
        addAll(progressiveUrls)
        url?.let(::add)
        addAll(fallbackUrls)
    }.any { location ->
        location.substringBefore('?').substringBefore('#').endsWith(".webp", ignoreCase = true)
    }
}

private fun Int.coerceInPages(pages: List<ViewerPageState>): Int {
    return if (pages.isEmpty()) 0 else coerceIn(0, pages.lastIndex)
}

private fun Int.coerceInMedia(media: List<ViewerMediaState>): Int {
    return if (media.isEmpty()) 0 else coerceIn(0, media.lastIndex)
}
