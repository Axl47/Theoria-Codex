package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.media.PostMediaKind
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.hasPendingGalleryMedia
import com.theoriacodex.app.viewer.newViewerPosts
import com.theoriacodex.app.viewer.viewerOverviewAvailable
import com.theoriacodex.app.media.isAnimatedImageMediaRef
import com.theoriacodex.app.media.isGifMediaRef
import com.theoriacodex.app.media.isPixivUgoiraMedia
import com.theoriacodex.app.media.mediaKind
import com.theoriacodex.app.media.postMediaIsPreviewStandIn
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
    val location = bestViewerLocation()
    return ViewerMediaState(
        key = ViewerMediaKey(postId = post.id, mediaIndex = mediaIndex),
        ref = copy(progressiveUrls = progressiveUrls.toList()),
        kind = kind,
        displayLocation = location,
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

fun reduceViewerState(state: ViewerUiState, action: ViewerAction, nowMs: Long = 0L): ViewerReduction {
    val reduction = reduceViewerAction(state, action, nowMs)
    val clip = reduction.state.controls.clip
    val clipped = if (clip == null || clip.mediaKey == reduction.state.currentMedia?.key) reduction.state else
        reduction.state.copy(controls = reduction.state.controls.copy(clip = null))
    val settled = clipped.settled(state, nowMs)
    val consumed = clipped.queue.entries.map { it.id } - settled.queue.entries.mapTo(mutableSetOf()) { it.id }
    val session = settled.session
    if (consumed.isEmpty() || session == null) return reduction.copy(state = settled)
    return reduction.copy(state = settled, effects = reduction.effects + ViewerEffect.ConsumeQueue(session, consumed))
}

private fun reduceViewerAction(state: ViewerUiState, action: ViewerAction, nowMs: Long): ViewerReduction {
    if (action is ViewerAction.ReplaceSession) return state.replaceSession(action)
    if (action is ViewerAction.SetBlocker) return state.reduceChannelAction(action, nowMs)

    val session = state.session ?: return ViewerReduction(state)
    return when (action) {
        is ViewerAction.ReplaceSession -> error("Handled above")
        is ViewerAction.AppendPosts -> state.ifCurrentSession(action.session) { appendPosts(action) }
        is ViewerAction.IncludeRelatedPosts -> state.ifCurrentSession(action.session) { includeRelatedPosts(action) }
        is ViewerAction.SelectPage, is ViewerAction.SelectMedia, is ViewerAction.Navigate -> state.movedByUser(state.moveTo(action))
        is ViewerAction.RestartDwell -> state.withControls(state.controls.copy(dwell = ViewerDwell(action.atMs, state.controls.dwell.held, action.interacting)))
        ViewerAction.ToggleChrome -> ViewerReduction(state.toggleChrome())
        is ViewerAction.SetChromeVisible ->
            ViewerReduction(if (action.visible == state.controls.chromeVisible) state else state.toggleChrome())
        ViewerAction.ToggleOverview -> state.reduceToggleOverview()
        is ViewerAction.ShowPanel -> ViewerReduction(state.showPanel(action.panel))
        is ViewerAction.HidePanel -> ViewerReduction(state.hidePanel(action.panel))
        is ViewerAction.SetPlaybackMode -> state.withControls(state.controls.copy(playbackMode = action.mode))
        is ViewerAction.PlaybackCompleted -> state.completePlayback(action, nowMs)
        is ViewerAction.ChannelAction -> state.reduceChannelAction(action, nowMs)
        ViewerAction.Play -> ViewerReduction(state.setPlaying(true))
        ViewerAction.Pause -> ViewerReduction(state.setPlaying(false).stopChannel())
        ViewerAction.TogglePlayback -> ViewerReduction(
            if (state.controls.playback.playing) state.setPlaying(false).stopChannel() else state.setPlaying(true),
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
                chromeVisible = true,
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
        copy(controls = controls.copy(locked = false, chromeVisible = true))
    }
}

private fun ViewerUiState.chooseStream(label: String): ViewerUiState {
    val picked = currentMedia?.key?.let { mapOf(it to ViewerEpisodeStream(label, pickedByHand = true)) }.orEmpty()
    val chosen = chooseEpisodeTracks { copy(streamLabel = label, episodeStreams = picked) }
    val failedHere = mediaError != null && mediaError.mediaKey.let { it == null || it == currentMedia?.key }
    return chosen.copy(
        mediaError = mediaError.takeUnless { failedHere },
        controls = chosen.controls.copy(playback = chosen.controls.playback.copy(playing = chosen.controls.playback.available)),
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
            playbackMode = carried.playbackMode, chromeVisible = carried.chromeVisible, slideshow = carried.slideshow,
            locked = carried.locked && watching, fillScreen = carried.fillScreen && watching, episode = carried.episode,
        ),
        related = previous.related.copy(extraPostIds = previous.related.extraPostIds - stream.toSet()),
        visit = previous.visit, blockers = previous.blockers,
        channel = previous.channel, source = previous.source, queue = ViewerQueueState(),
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
    val branchIds = (prefix + action.posts.map { it.id }).filterNot { it == anchor }.distinct()
    val added = newViewerPosts(pages.map { it.post.id }, action.posts)
    return copy(
        pages = pages + added.map { post ->
            post.toNewViewerPageState({ it.id in action.resolutionRequiredPostIds }, action.initialMediaIndices)
        },
        related = ViewerRelatedBranch(
            navigation = ViewerRelatedNavigation(anchor, branchIds),
            extraPostIds = related.extraPostIds + added.map { it.id },
        ),
    )
}

private fun ViewerUiState.reduceToggleOverview(): ViewerReduction =
    ViewerReduction(
        this.copy(
            controls = controls.copy(panel = controls.panelOutsideChrome()),
            overview = this.overview.copy(
                visible = this.overview.available && !this.overview.visible,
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

private fun ViewerUiState.prepareDismiss(): ViewerUiState {
    val paused = setPlaying(false).stopChannel()
    return paused.copy(controls = paused.controls.copy(panel = null, locked = false), overview = overview.copy(visible = false))
}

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

private fun ViewerUiState.reduceMediaFailed(action: ViewerAction.MediaFailed): ViewerReduction =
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

private fun ViewerUiState.reduceMediaReady(action: ViewerAction.MediaReady, nowMs: Long): ViewerReduction =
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

private fun ViewerUiState.newQueuePages(action: ViewerAction.QueueChanged): List<ViewerPageState> {
    val known = pages.mapTo(mutableSetOf()) { it.post.id }
    return action.entries.map { it.post }.filter { it.id !in known }.distinctBy { it.id }
        .map { post -> post.toNewViewerPageState({ it.id in action.resolutionRequiredPostIds }, emptyMap()) }
}

private fun ViewerUiState.withMedia(key: ViewerMediaKey, generation: Long, update: (ViewerMediaState) -> ViewerMediaState): ViewerUiState {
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
            mediaError = null,
        ),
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
            mediaError = null,
        ),
    )
}

private fun ViewerUiState.toggleChrome(): ViewerUiState {
    val visible = !controls.chromeVisible
    return copy(
        controls = controls.copy(
            chromeVisible = visible,
            panel = if (visible) controls.panel else controls.panelOutsideChrome(),
        ),
    )
}

private fun ViewerUiState.completePlayback(action: ViewerAction.PlaybackCompleted, nowMs: Long): ViewerReduction {
    if (session != action.session || currentMedia?.key != action.key ||
        currentMedia?.loadGeneration != action.loadGeneration || loopsPlayback || controls.clip != null) return ViewerReduction(this)
    if (controls.slideshow) return ViewerReduction(completeChannelPlayback(action, nowMs))
    if (!controls.playback.playing) return ViewerReduction(this)
    if (controls.playbackMode == ViewerPlaybackMode.NEXT) {
        if (restartsAtEnd(controls.dwell.elapsed(action.atMs))) {
            return ViewerReduction(if (action.looped) this else restartPlayback())
        }
        advanceInQueue()?.let { return it }
    }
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
    return moved.copy(state = state.copy(controls = state.controls.copy(dwell = state.controls.dwell.copy(held = held))))
}

private fun ViewerUiState.queuePosition(order: ViewerUiState): Pair<Int, Int>? {
    val index = com.theoriacodex.app.viewer.viewerPostNavigation(order).sourceIndices.indexOf(currentPageIndex).takeIf { it >= 0 } ?: return null
    return index to (currentPage?.selectedMediaIndex ?: 0)
}

internal fun ViewerUiState.advanceInQueue(skipsPost: Boolean = false): ViewerReduction? {
    val page = currentPage ?: return null
    if (!skipsPost && page.selectedMediaIndex < page.media.lastIndex) return selectMedia(page.selectedMediaIndex + 1)
    val navigation = com.theoriacodex.app.viewer.viewerPostNavigation(this)
    val nextIndex = navigation.sourceIndices.getOrNull(navigation.currentIndex + 1) ?: return null
    return selectPage(nextIndex).state.selectMedia(0)
}

private fun ViewerUiState.setSlideshow(running: Boolean): ViewerUiState {
    if (!running) return stopChannel()
    if (controls.slideshow) return this
    val started = restartPlayback()
    return started.copy(controls = started.controls.copy(
        slideshow = true, chromeVisible = false, panel = started.controls.panelOutsideChrome(),
        dwell = started.controls.dwell.copy(held = false),
    ), blockers = lastingBlockers())
}

private fun ViewerUiState.setPlaying(playing: Boolean): ViewerUiState {
    if (!controls.playback.available) return this
    if (playing && controls.playback.completed) return restartPlayback()
    return copy(
        controls = controls.copy(
            playback = controls.playback.copy(playing = playing),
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
            ),
        ),
    )
}

private fun ViewerUiState.setPlaybackRate(rate: Float): ViewerUiState {
    if (!controls.playback.available || rate <= 0f) return this
    return copy(
        controls = controls.copy(playback = controls.playback.copy(playbackRate = rate)),
    )
}

private fun ViewerUiState.requestResolution(session: ViewerSessionIdentity, postId: PostId?): ViewerReduction {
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

private fun ViewerUiState.replaceResolvedPost(post: Post, resolvedAtMs: Long?, recovered: Boolean): ViewerUiState {
    val pageIndex = pages.indexOfFirst { page -> page.post.id == post.id }
    if (pageIndex < 0) return this
    val previous = pages[pageIndex]
    val resolved = post.toViewerPageState(
        selectedMediaIndex = previous.targetMediaIndex,
        resolution = previous.resolution.copy(
            status = ViewerResolutionStatus.RESOLVED,
            message = null,
            recoverable = true,
            resolvedAtMs = resolvedAtMs,
        ),
    )
    if (previous.receivesLateStreams(resolved, recovered)) return withLateStreams(pageIndex, previous, resolved)
    val replacement = when {
        recovered -> resolved.withLoadGenerationsAfter(previous, step = 0L)
        series is ViewerSeries.Reading && previous.hasPendingGalleryMedia() -> resolved.withLoadGenerationsAfter(previous, step = 1L)
        else -> resolved
    }
    val updatedPages = pages.toMutableList().also { values -> values[pageIndex] = replacement }
    if (pageIndex != currentPageIndex) return copy(pages = updatedPages)
    val playback = playbackControlsFor(media = replacement.selectedMedia, playbackRate = controls.playback.playbackRate)
    return copy(
        pages = updatedPages,
        controls = controls.copy(
            playback = if (recovered && playback.available) controls.playback.copy(available = true) else playback,
        ),
        overview = overviewFor(replacement, series, visible = overview.visible),
        mediaError = null,
        channel = channel.copy(readyAtMs = null),
    )
}

private fun ViewerPageState.withLoadGenerationsAfter(previous: ViewerPageState, step: Long): ViewerPageState = copy(
    media = media.map { media ->
        previous.media.firstOrNull { it.key == media.key }?.let { media.copy(loadGeneration = it.loadGeneration + step) } ?: media
    },
)

private fun ViewerUiState.withCurrentMediaReadiness(ready: Boolean): ViewerUiState {
    val page = currentPage ?: return this
    val media = currentMedia ?: return this
    if (media.ready == ready) return this
    val updatedMedia = page.media.toMutableList().also { it[page.selectedMediaIndex] = media.copy(ready = ready) }
    return copy(pages = pages.toMutableList().also { it[currentPageIndex] = page.copy(media = updatedMedia) })
}

private fun ViewerUiState.resolutionFailed(action: ViewerAction.ResolutionFailed): ViewerUiState {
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

private fun ViewerUiState.updateResolution(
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

private fun ViewerUiState.retryMedia(session: ViewerSessionIdentity): ViewerReduction {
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
    )
    if (page.resolution.status == ViewerResolutionStatus.FAILED && page.resolution.recoverable) {
        return retried.requestResolution(session, page.post.id)
    }
    if (retriedMedia.ref.streams.isNotEmpty()) return ViewerReduction(retried)
    return ViewerReduction(retried, listOf(ViewerEffect.RetryMedia(session, recoverable.mediaKey)))
}

private inline fun ViewerUiState.currentPageEffect(
    effect: (ViewerPageState, ViewerMediaState) -> ViewerEffect,
): ViewerReduction {
    val page = currentPage ?: return ViewerReduction(this)
    val media = page.selectedMedia ?: return ViewerReduction(this)
    return ViewerReduction(this, listOf(effect(page, media)))
}

private inline fun ViewerUiState.ifCurrentSession(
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

private fun ImageRef.bestViewerLocation(): String? {
    return localPath?.takeIf(String::isNotBlank)
        ?: progressiveUrls.firstOrNull(String::isNotBlank)
        ?: url?.takeIf(String::isNotBlank)
        ?: fallbackUrls.firstOrNull(String::isNotBlank)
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
