package com.theoriacodex.app.settings

import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.ScreenBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil.request.Disposable
import com.theoriacodex.app.search.preloadPostPreviews
import com.theoriacodex.app.statistics.WrappedRecap
import com.theoriacodex.app.statistics.WrappedSlide
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.app.ui.components.ProvideFeedViewport
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.launch

@Composable
fun WrappedRecapScreen(
    recap: WrappedRecap,
    feedEnvironment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    onOpenCreator: (CreatorProfile) -> Unit = {},
    onCompareYear: (Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
    canOpenCreator: (CreatorProfile) -> Boolean = { true },
    initialPage: Int = 0,
    onPageChanged: (Int) -> Unit = {},
    onBack: () -> Unit,
) {
    ScreenBackHandler(onBack = onBack)
    val slides = recap.slides
    if (slides.isEmpty()) return
    val pagerState = rememberPagerState(initialPage.coerceIn(0, slides.lastIndex)) { slides.size }
    val currentOnPageChanged by rememberUpdatedState(onPageChanged)
    LaunchedEffect(pagerState) { snapshotFlow { pagerState.settledPage }.collect { currentOnPageChanged(it) } }
    val scope = rememberCoroutineScope()
    val goTo: (Int) -> Unit = { page -> scope.launch { pagerState.animateScrollToPage(page.coerceIn(0, slides.lastIndex)) } }
    WrappedPreloadEffect(slides, pagerState)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        WrappedDeck(recap, pagerState, feedEnvironment, onOpenPosts, onOpenCreator, canOpenCreator, onCompareYear, recoverPostMedia, onBack, goTo)
    }
}

@Composable
private fun WrappedDeck(
    recap: WrappedRecap,
    pagerState: PagerState,
    feedEnvironment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    onOpenCreator: (CreatorProfile) -> Unit,
    canOpenCreator: (CreatorProfile) -> Boolean,
    onCompareYear: (Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    onBack: () -> Unit,
    goTo: (Int) -> Unit,
) {
    val slides = recap.slides
    Column(Modifier.fillMaxSize()) {
        WrappedProgress(slides.size, pagerState.currentPage, goTo)
        WrappedHeader(recap, onBack)
        val latestGoTo by rememberUpdatedState(goTo)
        val edgeTaps = Modifier.pointerInput(pagerState) {
            detectEdgeTaps { forward -> latestGoTo(pagerState.currentPage + if (forward) 1 else -1) }
        }
        Box(Modifier.weight(1f).fillMaxWidth().testTag(WRAPPED_DECK_TAG).then(edgeTaps)) {
            ProvideFeedViewport {
                ProvideFeedMotion(pagerState) {
                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 0,
                        key = { page -> wrappedSlideKey(slides[page]) },
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        WrappedSlideContent(slides[page], feedEnvironment, onOpenPosts, onOpenCreator, canOpenCreator, onCompareYear, recoverPostMedia)
                    }
                }
            }
        }
        WrappedBottomBar(pagerState.currentPage, slides.size, goTo)
    }
}

@Composable
private fun WrappedSlideContent(
    slide: WrappedSlide,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    onOpenCreator: (CreatorProfile) -> Unit,
    canOpenCreator: (CreatorProfile) -> Boolean,
    onCompareYear: (Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
) {
    when (slide) {
        is WrappedSlide.Cover -> WrappedCoverSlide(slide)
        is WrappedSlide.Time -> WrappedTimeSlide(slide)
        is WrappedSlide.ArchivingRhythm -> WrappedArchivingRhythmSlide(slide, environment, onOpenPosts, recoverPostMedia)
        is WrappedSlide.MediaMix -> WrappedMediaMixSlide(slide, environment, onOpenPosts, recoverPostMedia)
        is WrappedSlide.TopCodex -> WrappedTopCodexSlide(slide, environment, onOpenPosts, recoverPostMedia)
        is WrappedSlide.MostRevisited -> WrappedMostRevisitedSlide(slide, environment, onOpenPosts, recoverPostMedia)
        is WrappedSlide.Sources -> WrappedSourcesSlide(slide, environment, onOpenPosts, recoverPostMedia)
        is WrappedSlide.Tags -> WrappedTagsSlide(slide, onOpenCreator, canOpenCreator)
        is WrappedSlide.SeriesHistory -> WrappedSeriesSlide(slide)
        is WrappedSlide.Summary -> WrappedSummarySlide(slide, onCompareYear)
    }
}

@Composable
private fun WrappedProgress(count: Int, current: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(count) { index ->
            Box(
                Modifier
                    .weight(1f)
                    .height(16.dp)
                    .testTag("wrapped-progress-$index")
                    .semantics {
                        contentDescription = "Slide ${index + 1} of $count"
                        selected = index == current
                    }
                    .clickable(interactionSource = null, indication = null, role = Role.Tab) { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                val color = if (index <= current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceVariant
                Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(color))
            }
        }
    }
}

@Composable
private fun WrappedHeader(recap: WrappedRecap, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = WrappedGutter, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("${recap.year}") }
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append("  ${recap.profileName}") }
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall.tabular(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
    }
}

private suspend fun PointerInputScope.detectEdgeTaps(onEdgeTap: (forward: Boolean) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val edge = WrappedGutter.toPx()
    val forward = when {
        down.position.x < edge -> false
        down.position.x > size.width - edge -> true
        else -> return@awaitEachGesture
    }
    val up = waitForUpOrCancellation()
    if (up != null && !up.isConsumed) onEdgeTap(forward)
}

@Composable
private fun WrappedBottomBar(current: Int, count: Int, goTo: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { goTo(current - 1) }, enabled = current > 0) { Text("Back") }
        Text(
            "${current + 1} / $count",
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = { goTo(current + 1) }, enabled = current < count - 1) { Text("Next") }
    }
}

@Composable
private fun WrappedPreloadEffect(slides: List<WrappedSlide>, pagerState: PagerState) {
    val context = LocalContext.current
    val screenWidthPx = LocalWindowInfo.current.containerSize.width
    LaunchedEffect(slides, screenWidthPx) {
        val considered = HashSet<PostId>()
        val inFlight = ArrayList<Disposable>()
        try {
            snapshotFlow { pagerState.currentPage }.collect { page ->
                inFlight.removeAll(Disposable::isDisposed)
                val ahead = (page + 1..page + PRELOAD_SLIDES_AHEAD)
                    .mapNotNull(slides::getOrNull)
                    .flatMap(::wrappedLivePosts)
                    .filter { post -> considered.add(post.id) }
                inFlight += preloadPostPreviews(context, ahead, screenWidthPx)
            }
        } finally {
            inFlight.forEach(Disposable::dispose)
        }
    }
}

internal fun wrappedLivePosts(slide: WrappedSlide): List<Post> = when (slide) {
    is WrappedSlide.ArchivingRhythm -> listOfNotNull(slide.bookends?.first?.post, slide.bookends?.latest?.post)
    is WrappedSlide.MediaMix -> slide.formats.mapNotNull { it.topPost.post }
    is WrappedSlide.TopCodex -> slide.top.coverPosts.take(TOP_CODEX_COVERS)
    is WrappedSlide.MostRevisited -> slide.posts.mapNotNull { it.featured.post }
    is WrappedSlide.Sources -> slide.topPostsBySource.mapNotNull { it.topPost.post }
    is WrappedSlide.Cover, is WrappedSlide.Time, is WrappedSlide.Tags,
    is WrappedSlide.SeriesHistory, is WrappedSlide.Summary -> emptyList()
}

private fun wrappedSlideKey(slide: WrappedSlide): String = when (slide) {
    is WrappedSlide.SeriesHistory -> "series-${slide.kind.name}"
    else -> slide::class.java.simpleName
}

private const val PRELOAD_SLIDES_AHEAD = 2
internal const val WRAPPED_DECK_TAG = "wrapped-deck"
internal const val TOP_CODEX_COVERS = 3
