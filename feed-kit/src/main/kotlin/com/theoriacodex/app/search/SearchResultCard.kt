package com.theoriacodex.app.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.theoriacodex.app.media.MediaDeliveryActivation
import com.theoriacodex.app.media.MediaDeliveryCandidate
import com.theoriacodex.app.media.animatedDurationLabel
import com.theoriacodex.app.media.fileComesFromDetails
import com.theoriacodex.app.media.isAuthoritativeDurationMedia
import com.theoriacodex.app.media.isGifMediaRef
import com.theoriacodex.app.media.isHttpNotFound
import com.theoriacodex.app.media.isPixivUgoiraPost
import com.theoriacodex.app.media.mergeResolvedPostForPresentation
import com.theoriacodex.app.media.postMediaItems
import com.theoriacodex.app.media.postPlaybackMediaCandidate
import com.theoriacodex.app.media.previewMediaDeliveryPlan
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.app.post.displayTitleOrNull
import com.theoriacodex.app.ui.components.LocalFeedViewport
import com.theoriacodex.app.viewer.ViewerReturnShelfId
import com.theoriacodex.app.viewer.ViewerReturnTransition
import com.theoriacodex.app.ui.components.FeedViewport
import com.theoriacodex.app.ui.components.onPlacedStateChanged
import com.theoriacodex.app.ui.components.rememberLifecycleStarted
import com.theoriacodex.app.viewer.LocalViewerReturnGrid
import com.theoriacodex.app.viewer.LocalViewerReturnShelf
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.PixivUgoiraPlayer
import com.theoriacodex.app.viewer.UgoiraSizeBucket
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.ViewerRendererControls
import com.theoriacodex.app.viewer.ViewerRendererEvents
import com.theoriacodex.app.viewer.ViewerReturnCorners
import com.theoriacodex.app.viewer.ViewerReturnRequest
import com.theoriacodex.app.viewer.answeredTooManyRequests
import com.theoriacodex.app.viewer.feedCardRetryDelayMs
import com.theoriacodex.app.viewer.retryingFeedCard
import com.theoriacodex.app.viewer.viewerReturnCorners
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.adapter.isRateLimitedSourceFailure
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class CardMediaFrame { Filled, Whole, Bare }

internal val LocalFeedCardWidthPx = staticCompositionLocalOf<Int?> { null }

internal val LocalCardMediaScale = staticCompositionLocalOf { ContentScale.Crop }

@Composable
fun SearchResultCard(
    post: Post,
    pixivUgoiraClient: PixivUgoiraClient?,
    acquiredDurationMs: Long? = null,
    showSourceBadge: Boolean = false,
    metadataLabel: String? = null,
    viewedMediaNumber: Int? = null,
    showWatchHistory: Boolean = false,
    mediaAspectRatio: Float? = null,
    showTitle: Boolean = true,
    liked: Boolean = false,
    isNew: Boolean = false,
    onToggleLike: (() -> Unit)? = null,
    resolvePostById: (suspend (PostId) -> Post?)? = null,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
    refreshOnPreviewError: Boolean = false,
    playbackDiagnosticsEnabled: Boolean = false,
    mediaFrame: CardMediaFrame = CardMediaFrame.Filled,
    onClick: (() -> Unit)?,
    onLongPress: (() -> Unit)? = null,
    onViewportChanged: (Boolean) -> Unit = {},
    onAuthoritativeDurationKnown: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val viewerReturn = LocalViewerReturnTransition.current
    val viewerReturnGrid = LocalViewerReturnGrid.current
    val viewerReturnShelf = LocalViewerReturnShelf.current
    val mediaGeometry = remember { SearchCardMediaGeometry() }
    val viewport = LocalFeedViewport.current
    val visibility = rememberMediaVisibility(post.id, hasFeedViewport = viewport != null, onViewportChanged)
    val lifecycleStarted by viewport?.lifecycleStarted ?: rememberLifecycleStarted()
    val playbackActive = visibility.visible && lifecycleStarted
    val autoplayProbe = rememberFeedAutoplayProbe(post.id)
    FeedAutoplayTraceEffect(
        post.id, autoplayProbe, mediaGeometry::visibleBoundsInWindow, { visibility.inWindow },
        { visibility.inFeed.takeIf { visibility.hasFeedViewport } }, { lifecycleStarted },
    )
    val videoActivation = remember(post.id) { FeedVideoActivation() }
    DisposableEffect(videoActivation) { onDispose { videoActivation.end() } }
    val resolution = remember(post.id) { SearchCardResolution(post.id, videoActivation::lookupFinished) }
    val cardShape = CardDefaults.elevatedShape
    val layoutDirection = LocalLayoutDirection.current
    val cardDensity = LocalDensity.current
    val mediaTracking = Modifier
        .onPlaced { coordinates -> mediaGeometry.coordinates = coordinates }
        .then(mediaVisibilityTracking(viewport, visibility))
        .then(rememberViewerReturnTracking(viewerReturn, viewerReturnGrid, viewerReturnShelf, post.id, mediaGeometry))
    val liftModifier = rememberCardLiftModifier(
        post, mediaGeometry::boundsInWindow, liked, onToggleLike, onLongPress,
    )
    val cardModifier = modifier
        .fillMaxWidth()
        .newPostMarking(isNew, cardShape, MaterialTheme.colorScheme.primary)
        .testTag(searchCardTestTag(post.id))
        .then(rememberFeedCardTouchDown(post))
        .then(
            if (onClick == null) {
                Modifier
            } else {
                Modifier.clickable {
                    viewerReturn?.openedFrom(
                        viewerReturnGrid,
                        mediaGeometry.boundsInWindow(),
                        shelfId = viewerReturnShelf,
                        corners = mediaGeometry.corners(cardShape, layoutDirection, cardDensity),
                        post = post.id,
                    )
                    onClick()
                }
            },
        )
        .then(liftModifier)
    val content: @Composable () -> Unit = {
        SearchCardContent(
            post, resolution, pixivUgoiraClient, playbackActive, visibility.visible, acquiredDurationMs, showSourceBadge, metadataLabel,
            viewedMediaNumber, showWatchHistory, mediaAspectRatio, showTitle, liked, isNew, onToggleLike, resolvePostById,
            recoverPostMedia, refreshOnPreviewError, playbackDiagnosticsEnabled, onAuthoritativeDurationKnown,
            mediaGeometry, mediaTracking, autoplayProbe, mediaFrame, videoActivation,
        )
    }
    if (mediaFrame == CardMediaFrame.Bare) Box(cardModifier) { content() } else ElevatedCard(cardModifier) { content() }
}

private fun mediaVisibilityTracking(viewport: FeedViewport?, visibility: SearchCardVisibility): Modifier {
    val placedAndWindow = Modifier
        .onPlacedStateChanged(visibility.onPlacedChanged)
        .onVisibilityChanged(minFractionVisible = 0f) { visible -> visibility.inWindow = visible }
    if (viewport == null) return placedAndWindow
    return placedAndWindow.onVisibilityChanged(minFractionVisible = 0f, viewportBounds = viewport.bounds) { visible -> visibility.inFeed = visible }
}

@Composable
private fun rememberViewerReturnTracking(
    viewerReturn: ViewerReturnTransition?,
    grid: String?,
    shelf: ViewerReturnShelfId?,
    postId: PostId,
    mediaGeometry: SearchCardMediaGeometry,
): Modifier {
    val cardShape = CardDefaults.elevatedShape
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    val target by remember(viewerReturn, grid, postId, shelf) {
        derivedStateOf { viewerReturn?.takeIf { it.request == ViewerReturnRequest(grid, postId, shelf) } }
    }
    val pending = target ?: return Modifier
    return Modifier.onGloballyPositioned { coordinates ->
        pending.recordBounds(
            grid, postId, coordinates.boundsInWindow(clipBounds = false), shelf,
            mediaGeometry.corners(cardShape, layoutDirection, density),
        )
    }
}

@Stable
private class SearchCardVisibility {
    var hasFeedViewport = false
    var placed by mutableStateOf(false)
    var inFeed by mutableStateOf(false)
    var inWindow by mutableStateOf(false)
    val onPlacedChanged: (Boolean) -> Unit = { placed = it }
    val visible: Boolean get() = placed && (inFeed || !hasFeedViewport) && inWindow
}

@Composable
private fun rememberMediaVisibility(postId: PostId, hasFeedViewport: Boolean, onViewportChanged: (Boolean) -> Unit): SearchCardVisibility {
    val visibility = remember { SearchCardVisibility() }
    visibility.hasFeedViewport = hasFeedViewport
    DisposableEffect(visibility) {
        onDispose {
            visibility.placed = false
            visibility.inFeed = false
            visibility.inWindow = false
        }
    }
    val visible = visibility.visible
    DisposableEffect(postId, visible) {
        if (!visible) return@DisposableEffect onDispose {}
        val report = onViewportChanged
        report(true)
        onDispose { report(false) }
    }
    return visibility
}

private class SearchCardMediaGeometry {
    var coordinates: LayoutCoordinates? = null
    var titleBelowMedia = false
    var rounded = true
    private var cornersSize = IntSize.Zero
    private var cornersTitleBelowMedia = false
    private var cachedCorners: ViewerReturnCorners? = null

    fun boundsInWindow(): Rect? = coordinates?.takeIf { it.isAttached }?.boundsInWindow(clipBounds = false)

    fun visibleBoundsInWindow(): Rect? = coordinates?.takeIf { it.isAttached }?.boundsInWindow()

    fun corners(shape: Shape, layoutDirection: LayoutDirection, density: Density): ViewerReturnCorners {
        if (!rounded) return ViewerReturnCorners()
        val size = coordinates?.size ?: IntSize.Zero
        val cached = cachedCorners
        if (cached != null && size == cornersSize && titleBelowMedia == cornersTitleBelowMedia) return cached
        return viewerReturnCorners(shape.createOutline(size.toSize(), layoutDirection, density), titleBelowMedia).also {
            cachedCorners = it
            cornersSize = size
            cornersTitleBelowMedia = titleBelowMedia
        }
    }
}

@Stable
internal class SearchCardResolution(private val postId: PostId, private val onResolved: () -> Unit) {
    var resolvedPost by mutableStateOf<Post?>(null)
        private set
    var pending by mutableStateOf(false)
        private set
    var lookupError by mutableStateOf<Throwable?>(null)
        private set
    var failedLookups = 0
        private set
    private var attempted = false
    private val recoveryAttemptedUrls = mutableSetOf<String>()

    fun requestPreview(scope: CoroutineScope, resolver: (suspend (PostId) -> Post?)?) {
        if (attempted || resolver == null) return
        attempted = true
        pending = true
        scope.launch {
            try {
                resolvedPost = runCatchingPreservingCancellation { resolver(postId) }.getOrElse { error ->
                    failedLookups += 1
                    lookupError = error
                    null
                } ?: return@launch
                onResolved()
            } finally {
                pending = false
            }
        }
    }

    fun forgetFailedLookup() {
        lookupError = null
        attempted = false
    }

    fun canRecover(canRecoverAtAll: Boolean, error: Throwable, location: String?): Boolean =
        canRecoverAtAll && isHttpNotFound(error) && recoveryAttemptedUrls.add(location.orEmpty())

    suspend fun recover(
        current: Post,
        failedRef: ImageRef,
        recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    ): Boolean {
        val shown = resolvedPost
        val base = shown ?: current
        val recovered = runCatchingPreservingCancellation { recoverPostMedia?.invoke(base, failedRef) }.getOrNull()
        if (resolvedPost !== shown || recovered == null || recovered == base) return false
        resolvedPost = recovered
        return true
    }
}

@Stable
private class SearchCardImageProgress {
    var displayedIndex by mutableIntStateOf(0)
    var preparedIndex by mutableIntStateOf(0)
    var hasVisibleImage by mutableStateOf(false)
    var posterMemoryCacheKey by mutableStateOf<MemoryCache.Key?>(null)
    var loads by mutableIntStateOf(0)
        private set
    var exhausted by mutableStateOf(false)
    private val errors = mutableListOf<Throwable>()

    fun noteError(error: Throwable) {
        errors += error
    }

    suspend fun reloadAfterDelay() {
        delay(errors.feedCardRetryDelayMs(loads) ?: return)
        errors.clear()
        exhausted = false
        displayedIndex = 0
        loads += 1
    }

    fun onImageShown(result: SuccessResult, activation: MediaDeliveryActivation?) {
        hasVisibleImage = true
        preparedIndex = displayedIndex
        if (activation != MediaDeliveryActivation.ANIMATION_UPGRADE) posterMemoryCacheKey = result.memoryCacheKey
    }
}

private class SearchCardWatch(
    val watchedPost: Post?,
    val viewedMediaNumber: Int?,
    val watchedDescription: String?,
    val previewPost: Post,
)

@Composable
private fun rememberSearchCardWatch(
    post: Post,
    effectivePost: Post,
    showWatchHistory: Boolean,
    metadataLabel: String?,
    viewedMediaNumber: Int?,
): SearchCardWatch {
    val (lastPosition, watchedHistoryEntry) = rememberPostWatchEntry(post.id).value
    val lastMediaNumber = lastPosition?.mediaNumber
    val watchedEntry = watchedHistoryEntry.takeIf { showWatchHistory }
    val watchedDescription = watchedEntry?.takeIf { metadataLabel == null }?.let {
        val watchedAt = relativeTimeLabel(System.currentTimeMillis(), lastPosition?.lastViewedAt ?: it.viewedAtEpochMs)
        "Watched ${watchedAt.lowercase(Locale.US)}"
    }
    val watchedPost = watchedHistoryEntry?.post
    val previewPost = remember(effectivePost, watchedPost, lastMediaNumber) { cardPreviewPost(effectivePost, lastMediaNumber, watchedPost) }
    return SearchCardWatch(watchedPost, viewedMediaNumber ?: watchedEntry?.maxViewedMediaNumber, watchedDescription, previewPost)
}

internal fun cardPreviewPost(post: Post, lastMediaNumber: Int?, watchedPost: Post?): Post {
    val previewSource = if (lastMediaNumber != null && lastMediaNumber > postMediaItems(post).size && watchedPost != null) {
        mergeResolvedPostForPresentation(original = post, resolved = watchedPost)
    } else {
        post
    }
    return postForCardPreview(previewSource, lastMediaNumber)
}

@Composable
private fun SearchCardContent(
    post: Post,
    resolution: SearchCardResolution,
    pixivUgoiraClient: PixivUgoiraClient?,
    playbackActive: Boolean,
    mediaVisible: Boolean,
    acquiredDurationMs: Long?,
    showSourceBadge: Boolean,
    metadataLabel: String?,
    viewedMediaNumber: Int?,
    showWatchHistory: Boolean,
    mediaAspectRatio: Float?,
    showTitle: Boolean,
    liked: Boolean,
    isNew: Boolean,
    onToggleLike: (() -> Unit)?,
    resolvePostById: (suspend (PostId) -> Post?)?,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    refreshOnPreviewError: Boolean,
    playbackDiagnosticsEnabled: Boolean,
    onAuthoritativeDurationKnown: (Long) -> Unit,
    mediaGeometry: SearchCardMediaGeometry,
    mediaTracking: Modifier,
    autoplayProbe: FeedAutoplayProbe?,
    mediaFrame: CardMediaFrame,
    videoActivation: FeedVideoActivation,
) {
    val resolvedPost = resolution.resolvedPost
    val effectivePost = remember(post, resolvedPost) {
        resolvedPost?.let { resolved -> mergeResolvedPostForPresentation(original = post, resolved = resolved) } ?: post
    }
    val watch = rememberSearchCardWatch(post, effectivePost, showWatchHistory, metadataLabel, viewedMediaNumber)
    val title = effectivePost.displayTitleOrNull()
    val supportingContent = searchCardSupportingContent(
        title = title,
        metadataLabel = metadataLabel,
        showWatchedBadge = watch.watchedDescription != null,
        showSourceBadge = showSourceBadge,
    )
    val previewPost = watch.previewPost
    val videoRef = remember(
        effectivePost.id.source, effectivePost.id.sourcePostId, previewPost.media, previewPost.full, previewPost.preview,
    ) {
        resolveCardVideoRef(previewPost)
    }
    val imageDeliveryPlan = remember(previewPost) { previewMediaDeliveryPlan(previewPost) }
    val progress = remember(effectivePost.id, imageDeliveryPlan) { SearchCardImageProgress() }
    val previewCandidate = imageDeliveryPlan.candidates.getOrNull(progress.displayedIndex)
    val ratio = remember(post.id, mediaAspectRatio) { mediaAspectRatio ?: previewAspectRatio(post) }
    val screenWidthPx = LocalWindowInfo.current.containerSize.width
    val cardWidthPx = LocalFeedCardWidthPx.current ?: (screenWidthPx / 2)
    val decodeSize = remember(screenWidthPx, ratio, cardWidthPx) { feedPreviewDecodeSize(screenWidthPx, ratio, cardWidthPx) }
    val imageModel = rememberSearchCardImageModel(previewCandidate, progress, effectivePost.id.source, decodeSize)
    SearchCardImageUpgradeEffect(
        imageDeliveryPlan, progress, decodeSize, effectivePost, playbackActive, resolution, recoverPostMedia,
    )
    CardVideoLookupEffect(effectivePost, videoRef, resolution, resolvePostById, playbackActive, videoActivation)
    val titleBelowMedia = mediaFrame == CardMediaFrame.Filled && showTitle && supportingContent.showTitleFooter
    SideEffect {
        mediaGeometry.titleBelowMedia = titleBelowMedia
        mediaGeometry.rounded = mediaFrame != CardMediaFrame.Whole
    }
    SearchCardFrame(mediaFrame, ratio, sized = knownAspectRatio(post) != null, Modifier.testTag(searchMediaTestTag(post.id)).then(mediaTracking), {
        SearchCardMedia(
            effectivePost, watch.watchedPost, pixivUgoiraClient, title ?: effectivePost.id.sourcePostId, playbackActive,
            mediaVisible, videoRef, imageModel, imageDeliveryPlan.candidates.lastIndex, previewCandidate, progress, resolution,
            resolvePostById, recoverPostMedia, refreshOnPreviewError, playbackDiagnosticsEnabled, onAuthoritativeDurationKnown,
            autoplayProbe, videoActivation,
        )
    }) {
        if (mediaFrame != CardMediaFrame.Bare) SearchCardBadges(
            effectivePost, watch.viewedMediaNumber, watch.watchedDescription, liked, onToggleLike, metadataLabel, showSourceBadge,
            supportingContent.showPreviewContext, animatedDurationLabel(effectivePost, acquiredDurationMs), isNew,
        )
    }
    if (titleBelowMedia) SearchCardTitle(requireNotNull(title))
}

@Composable
private fun SearchCardFrame(
    frame: CardMediaFrame,
    ratio: Float,
    sized: Boolean,
    placed: Modifier,
    media: @Composable () -> Unit,
    badges: @Composable BoxScope.() -> Unit,
) {
    val whole = frame == CardMediaFrame.Whole
    Box(if (frame == CardMediaFrame.Filled) Modifier.fillMaxWidth().aspectRatio(ratio) else Modifier.fillMaxSize()) {
        Box((if (whole && sized) Modifier.align(Alignment.Center).aspectRatio(ratio) else Modifier.fillMaxSize()).then(placed)) {
            CompositionLocalProvider(LocalCardMediaScale provides if (whole) ContentScale.Fit else ContentScale.Crop, content = media)
        }
        badges()
    }
}

@Composable
private fun CardVideoLookupEffect(
    post: Post,
    videoRef: ImageRef?,
    resolution: SearchCardResolution,
    resolvePostById: (suspend (PostId) -> Post?)?,
    playbackActive: Boolean,
    activation: FeedVideoActivation,
) {
    val scope = rememberCoroutineScope()
    val currentResolvePostById by rememberUpdatedState(resolvePostById)
    LaunchedEffect(post.id, videoRef?.url, videoRef?.localPath, resolvePostById != null, playbackActive, post.fileComesFromDetails) {
        if (playbackActive && videoRef == null && resolution.resolvedPost == null && post.fileComesFromDetails) {
            resolution.requestPreview(scope, currentResolvePostById)
        }
    }
    LaunchedEffect(resolution, resolution.lookupError, playbackActive) {
        val error = resolution.lookupError ?: return@LaunchedEffect
        if (error.isRateLimitedSourceFailure) {
            if (!playbackActive) resolution.forgetFailedLookup()
        } else if (playbackActive) {
            delay(error.feedCardRetryDelayMs(resolution.failedLookups - 1) ?: return@LaunchedEffect)
            resolution.forgetFailedLookup()
            resolution.requestPreview(scope, currentResolvePostById)
        }
    }
    val awaitingVideo = playbackActive && videoRef == null && resolution.pending
    LaunchedEffect(activation, awaitingVideo, videoRef == null) {
        if (awaitingVideo) activation.begin() else if (videoRef == null) activation.end()
    }
}

@Composable
private fun rememberSearchCardImageModel(
    candidate: MediaDeliveryCandidate?,
    progress: SearchCardImageProgress,
    source: SourceKey,
    decodeSize: FeedPreviewDecodeSize,
): ImageRequest? {
    val context = LocalContext.current
    val url = candidate?.location
    val isRetry = progress.loads > 0
    return remember(context, url, source, decodeSize, isRetry) {
        url?.let {
            buildFeedImageRequest(
                context = context,
                url = it,
                sourceKey = source,
                decodeSize = decodeSize,
                placeholderMemoryCacheKey = progress.posterMemoryCacheKey.takeIf {
                    candidate.activation == MediaDeliveryActivation.ANIMATION_UPGRADE
                },
                progressiveGif = ProgressiveGif.FEED_CARD.takeIf { isGifMediaRef(candidate.ref) },
                isCardRetry = isRetry,
            )
        }
    }
}

@Composable
private fun SearchCardTitle(title: String) {
    Column(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SearchCardImageUpgradeEffect(
    plan: com.theoriacodex.app.media.MediaDeliveryPlan,
    progress: SearchCardImageProgress,
    decodeSize: FeedPreviewDecodeSize,
    post: Post,
    playbackActive: Boolean,
    resolution: SearchCardResolution,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
) {
    LaunchedEffect(progress, progress.exhausted, playbackActive) {
        if (progress.exhausted && playbackActive) progress.reloadAfterDelay()
    }
    val context = LocalContext.current
    val pendingUpgrades = remember(plan, progress.displayedIndex) { plan.upgradeIndicesAfter(progress.displayedIndex) }
    val upgradesToAnimation = pendingUpgrades.firstOrNull()
        ?.let { index -> plan.candidates[index].activation == MediaDeliveryActivation.ANIMATION_UPGRADE } == true
    val upgradeWanted = !upgradesToAnimation || playbackActive
    val gate = rememberFeedCardGate()
    val upgradeReady = upgradeWanted && (progress.hasVisibleImage || (upgradesToAnimation && progress.loads == 0))
    LaunchedEffect(plan, progress.displayedIndex, progress.preparedIndex, upgradeReady, decodeSize) {
        if (!upgradeReady || progress.displayedIndex != progress.preparedIndex) {
            return@LaunchedEffect
        }
        if (upgradesToAnimation) gate.awaitStart()
        retryingFeedCard { isRetry ->
            val errors = pendingUpgrades.map { nextIndex ->
                tryImageUpgrade(context, plan, nextIndex, progress, decodeSize, post, upgradesToAnimation, resolution, recoverPostMedia, isRetry)
                    ?: return@retryingFeedCard emptyList()
            }
            errors.takeIf { upgradesToAnimation }.orEmpty()
        }
    }
}

private suspend fun tryImageUpgrade(
    context: android.content.Context,
    plan: com.theoriacodex.app.media.MediaDeliveryPlan,
    nextIndex: Int,
    progress: SearchCardImageProgress,
    decodeSize: FeedPreviewDecodeSize,
    post: Post,
    upgradesToAnimation: Boolean,
    resolution: SearchCardResolution,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    isRetry: Boolean,
): Throwable? {
    val candidate = plan.candidates[nextIndex]
    val result = runCatchingPreservingCancellation {
        context.imageLoader.execute(
            buildFeedImageRequest(
                context = context,
                url = candidate.location,
                sourceKey = post.id.source,
                decodeSize = decodeSize,
                progressiveGif = ProgressiveGif.FEED_CARD.takeIf { isGifMediaRef(candidate.ref) },
                isCardRetry = isRetry,
            ),
        )
    }.getOrElse { return it }
    if (result !is ErrorResult) {
        progress.preparedIndex = nextIndex
        progress.displayedIndex = nextIndex
        return null
    }
    val recovered = upgradesToAnimation && recoverFailedUpgrade(result.throwable, candidate, post, resolution, recoverPostMedia)
    return result.throwable.takeUnless { recovered }
}

private suspend fun recoverFailedUpgrade(
    error: Throwable,
    candidate: MediaDeliveryCandidate,
    post: Post,
    resolution: SearchCardResolution,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
): Boolean = resolution.canRecover(recoverPostMedia != null, error, candidate.location) &&
    resolution.recover(post, candidate.ref.copy(url = candidate.location), recoverPostMedia)

@Composable
private fun SearchCardMedia(
    post: Post,
    watchedPost: Post?,
    pixivUgoiraClient: PixivUgoiraClient?,
    description: String,
    playbackActive: Boolean,
    mediaVisible: Boolean,
    videoRef: ImageRef?,
    imageModel: ImageRequest?,
    lastCandidateIndex: Int,
    previewCandidate: MediaDeliveryCandidate?,
    progress: SearchCardImageProgress,
    resolution: SearchCardResolution,
    resolvePostById: (suspend (PostId) -> Post?)?,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    refreshOnPreviewError: Boolean,
    playbackDiagnosticsEnabled: Boolean,
    onAuthoritativeDurationKnown: (Long) -> Unit,
    autoplayProbe: FeedAutoplayProbe?,
    videoActivation: FeedVideoActivation,
) {
    val scope = rememberCoroutineScope()
    val videoPlayback = rememberCardVideoPlayback(videoRef, post.id.source, videoActivation)
    val videoFailure = rememberCardVideoFailure(post, videoPlayback, videoActivation, resolution.pending, playbackActive)
    FeedAutoplayVideoEffect(autoplayProbe, videoRef, post, videoFailure.failed)
    when {
        isPixivUgoiraPost(post) && pixivUgoiraClient != null -> PixivUgoiraPlayer(
            postId = post.id.sourcePostId,
            client = pixivUgoiraClient,
            controls = ViewerRendererControls.feedCard(playbackActive),
            events = remember(onAuthoritativeDurationKnown) { ViewerRendererEvents.feedCard(onAuthoritativeDurationKnown) },
            modifier = Modifier.fillMaxSize(),
            contentDescription = description,
            contentScale = LocalCardMediaScale.current,
            sizeBucket = UgoiraSizeBucket.CARD,
            loadingPreview = { SearchCardAnimationPoster(imageModel, description, progress, lastCandidateIndex) },
        )
        videoRef != null && !videoFailure.failed -> SearchVideoPreview(
            media = videoRef,
            mediaIndex = searchCardVideoIndex(post, watchedPost, videoRef),
            postId = post.id,
            sourceKey = post.id.source,
            playbackDiagnosticsEnabled = playbackDiagnosticsEnabled,
            isActive = playbackActive,
            keepLeaseWhileInactive = mediaVisible,
            resolvedPlayback = videoPlayback,
            autoplayProbe = autoplayProbe,
            cardActivation = videoActivation,
            isRetry = videoFailure.failures > 0,
            previewModel = imageModel,
            modifier = Modifier.fillMaxSize(),
            onPlaybackError = { error ->
                videoFailure.record(error)
                if (error?.answeredTooManyRequests != true && resolution.resolvedPost == null && (refreshOnPreviewError || post.isVideo)) {
                    videoActivation.restartIfShown()
                    resolution.requestPreview(scope, resolvePostById)
                }
            },
            onDurationKnown = { durationMs -> if (isAuthoritativeDurationMedia(post, videoRef)) onAuthoritativeDurationKnown(durationMs) },
        )
        imageModel != null -> key(progress.loads) {
            FeedAsyncImage(
                model = imageModel,
                contentDescription = description,
                contentScale = LocalCardMediaScale.current,
                modifier = Modifier.fillMaxSize(),
                isActive = playbackActive,
                onSuccess = { result -> progress.onImageShown(result, previewCandidate?.activation) },
                onError = { state ->
                    handleSearchCardImageError(
                        state.result.throwable, post, previewCandidate, progress, lastCandidateIndex, resolution,
                        resolvePostById, recoverPostMedia, refreshOnPreviewError, scope,
                    )
                },
            )
        }
        else -> MissingPreview()
    }
}

@Composable
private fun MissingPreview() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = "No preview", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun rememberCardVideoFailure(
    post: Post,
    playback: VideoPlaybackRequest?,
    activation: FeedVideoActivation,
    lookupPending: Boolean,
    playbackActive: Boolean,
): CardVideoFailure {
    val failure = remember(post.id.source, post.id.sourcePostId, playback) { CardVideoFailure() }
    LaunchedEffect(activation, failure.failed, lookupPending, playbackActive) {
        if (!failure.failed) return@LaunchedEffect
        if (lookupPending && playbackActive) activation.begin() else activation.end()
    }
    LaunchedEffect(failure, failure.failed, playbackActive) {
        if (failure.failed && playbackActive) failure.clearAfterDelay()
    }
    return failure
}

@Stable
private class CardVideoFailure {
    var failed by mutableStateOf(false)
        private set
    var failures = 0
        private set
    private var retryDelayMs: Long? = null

    fun record(error: Throwable?) {
        retryDelayMs = error?.feedCardRetryDelayMs(failures)
        failures += 1
        failed = true
    }

    suspend fun clearAfterDelay() {
        delay(retryDelayMs ?: return)
        failed = false
    }
}

@Composable
private fun SearchCardAnimationPoster(
    imageModel: ImageRequest?,
    description: String,
    progress: SearchCardImageProgress,
    lastCandidateIndex: Int,
) {
    FeedAsyncImage(
        model = imageModel,
        contentDescription = description,
        contentScale = LocalCardMediaScale.current,
        modifier = Modifier.fillMaxSize(),
        isActive = false,
        onError = { if (progress.displayedIndex < lastCandidateIndex) progress.displayedIndex += 1 },
    )
}

private fun searchCardVideoIndex(post: Post, watchedPost: Post?, videoRef: ImageRef): Int =
    postMediaItems(post).indexOf(videoRef).takeIf { it >= 0 }
        ?: watchedPost?.let { postMediaItems(it).indexOf(videoRef).takeIf { index -> index >= 0 } }
        ?: 0

private fun handleSearchCardImageError(
    error: Throwable,
    post: Post,
    candidate: MediaDeliveryCandidate?,
    progress: SearchCardImageProgress,
    lastCandidateIndex: Int,
    resolution: SearchCardResolution,
    resolvePostById: (suspend (PostId) -> Post?)?,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    refreshOnPreviewError: Boolean,
    scope: CoroutineScope,
) {
    val canAdvance = !progress.hasVisibleImage && progress.displayedIndex < lastCandidateIndex
    progress.noteError(error)
    val giveUp = {
        if (canAdvance) progress.displayedIndex += 1 else progress.exhausted = true
    }
    val previewUrl = candidate?.location
    val failedRef = candidate?.ref?.copy(url = previewUrl)
    if (failedRef != null && resolution.canRecover(recoverPostMedia != null, error, previewUrl)) {
        scope.launch {
            if (resolution.recover(post, failedRef, recoverPostMedia)) progress.exhausted = true else giveUp()
        }
    } else {
        giveUp()
        if (!canAdvance && resolution.resolvedPost == null && refreshOnPreviewError) resolution.requestPreview(scope, resolvePostById)
    }
}

internal data class SearchCardSupportingContent(
    val showTitleFooter: Boolean,
    val showPreviewContext: Boolean,
)

internal fun searchCardSupportingContent(
    title: String?,
    metadataLabel: String?,
    showWatchedBadge: Boolean,
    showSourceBadge: Boolean,
): SearchCardSupportingContent {
    return SearchCardSupportingContent(
        showTitleFooter = title != null,
        showPreviewContext = metadataLabel != null || showWatchedBadge || showSourceBadge,
    )
}

internal fun imageCountBadgeLabel(count: Int, viewedMediaNumber: Int?): String {
    val progress = viewedMediaNumber?.coerceIn(1, count)
    return progress?.let { "$it/$count" } ?: count.toString()
}

fun postMediaCount(post: Post): Int {
    post.mediaCount?.takeIf { it > 0 }?.let { return it }
    return post.media.count { !it.url.isNullOrBlank() || !it.localPath.isNullOrBlank() }.coerceAtLeast(1)
}

internal fun resolveCardVideoRef(post: Post): ImageRef? {
    return postPlaybackMediaCandidate(post)?.ref
}

fun previewAspectRatio(post: Post): Float = knownAspectRatio(post) ?: 1f

private fun knownAspectRatio(post: Post): Float? {
    val width = post.width ?: return null
    val height = post.height ?: return null
    if (width <= 0 || height <= 0) return null
    return width.toFloat() / height.toFloat()
}
