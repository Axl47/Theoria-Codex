package com.theoriacodex.app.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import com.theoriacodex.app.ui.components.rememberQuickReturn
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.domain.model.GalleryReadingMode
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.theoriacodex.app.media.PostMediaKind
import com.theoriacodex.app.media.isGifMediaRef
import com.theoriacodex.app.media.mediaKind
import com.theoriacodex.app.media.stillPreview
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.hasPendingGalleryMedia
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class ViewerReadingModeChoice(
    val selected: GalleryReadingMode,
    val available: List<GalleryReadingMode>,
    val onSelect: (GalleryReadingMode) -> Unit,
)

internal class ViewerPageLayoutChoice(val selected: PageLayout, val onSelect: (PageLayout) -> Unit)

@Composable
internal fun ViewerMediaOverviewGrid(
    post: Post,
    items: List<ViewerMediaOverviewItem>,
    selectedMediaIndex: Int,
    onMediaSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    readingModes: ViewerReadingModeChoice? = null,
    pageLayouts: ViewerPageLayoutChoice? = null,
) {
    val selected = remember(items, selectedMediaIndex) { items.indexOfFirst { it.mediaIndex == selectedMediaIndex }.coerceAtLeast(0) }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = selected)
    var switchShown by remember { mutableStateOf(true) }
    val quickReturn = rememberQuickReturn { switchShown = it }
    Box(modifier.background(Color.Black).nestedScroll(quickReturn)) {
        com.theoriacodex.app.ui.components.AdaptiveMediaGrid(
            state = grid, modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            contentPadding = PaddingValues(top = if (readingModes != null) 64.dp + OVERVIEW_SWITCH_HEIGHT else 64.dp, bottom = 24.dp + viewerDockInset()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items, key = { it.mediaIndex }) { item ->
                ViewerOverviewCell(post.id.source, item, item.mediaIndex == selectedMediaIndex) { onMediaSelected(item.mediaIndex) }
            }
        }
        readingModes?.let { ViewerOverviewSwitches(it, pageLayouts, switchShown) }
    }
}

@Composable
private fun ViewerOverviewSwitches(modes: ViewerReadingModeChoice, layouts: ViewerPageLayoutChoice?, shown: Boolean) {
    val reveal by animateFloatAsState(if (shown) 1f else 0f, tween(TheoriaMotion.SHORT_MS), label = "Overview switches")
    val height = with(LocalDensity.current) { OVERVIEW_SWITCH_HEIGHT.toPx() }
    Row(
        Modifier.fillMaxWidth().padding(top = 64.dp).height(OVERVIEW_SWITCH_HEIGHT).padding(horizontal = 10.dp, vertical = 4.dp)
            .graphicsLayer { translationY = -height * (1f - reveal); alpha = reveal },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ViewerSegmentedChoice(modes.available, modes.selected, { it.label }, modes.onSelect, shown, Modifier.weight(1f))
        layouts?.let { ViewerSegmentedChoice(PageLayout.entries, it.selected, { layout -> layout.label }, it.onSelect, shown, Modifier.weight(1f)) }
    }
}

@Composable
private fun <T> ViewerSegmentedChoice(
    options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, enabled: Boolean, modifier: Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {},
                label = { Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

private val GalleryReadingMode.label: String
    get() = when (this) {
        GalleryReadingMode.LEFT_TO_RIGHT -> "Left to right"
        GalleryReadingMode.RIGHT_TO_LEFT -> "Right to left"
        GalleryReadingMode.VERTICAL -> "Vertical"
    }

private val PageLayout.label: String
    get() = when (this) {
        PageLayout.SINGLE -> "One page"
        PageLayout.SPREAD -> "Two pages"
        PageLayout.SPREAD_COVER_ALONE -> "Cover alone"
    }

private val OVERVIEW_SWITCH_HEIGHT = 48.dp

@Composable
private fun ViewerOverviewCell(source: SourceKey, item: ViewerMediaOverviewItem, selected: Boolean, onSelect: () -> Unit) {
    val border = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    Box(Modifier.fillMaxWidth().aspectRatio(0.72f)
        .border(if (selected) 2.dp else 1.dp, border).background(Color.Black).clickable(onClick = onSelect),
        contentAlignment = Alignment.Center,
    ) {
        ViewerOverviewPoster(source, item)
        Text("${item.mediaIndex + 1}", color = Color.White, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.TopStart).background(Color.Black.copy(alpha = 0.62f))
                .padding(horizontal = 6.dp, vertical = 3.dp))
        item.kind.overviewBadgeLabel?.let { label ->
            ViewerOverviewBadge(item.kind, label, Modifier.align(Alignment.BottomEnd))
        }
    }
}

@Composable
private fun ViewerOverviewPoster(source: SourceKey, item: ViewerMediaOverviewItem) {
    val thumbnail = rememberViewerThumbnailRequest(source, item)
    if (thumbnail == null) {
        Text("Preview unavailable", color = Color.White, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        return
    }
    val imageModifier = Modifier.fillMaxSize().padding(4.dp)
    AsyncImage(thumbnail, "Media ${item.mediaIndex + 1}: ${item.kind.overviewAccessibilityLabel}", imageModifier, contentScale = ContentScale.Fit)
    if (item.posterLocation != item.thumbnailLocation) ViewerOverviewOriginal(source, item, imageModifier)
}

@Composable
private fun ViewerOverviewOriginal(source: SourceKey, item: ViewerMediaOverviewItem, modifier: Modifier) {
    var rested by remember(item.posterLocation) { mutableStateOf(false) }
    LaunchedEffect(item.posterLocation) {
        delay(VIEWER_SHARP_SETTLE_MS)
        rested = true
    }
    val original = rememberViewerPosterRequest(source, item)
    val fadingIn = remember(original) { original?.newBuilder()?.crossfade(true)?.build() }
    if (rested && fadingIn != null) AsyncImage(fadingIn, null, modifier, contentScale = ContentScale.Fit)
}

internal const val VIEWER_SHARP_SETTLE_MS = 250L

@Composable
internal fun WarmViewerPageThumbnails(
    postId: PostId, items: List<ViewerMediaOverviewItem>, mediaIndex: Int, mediaSettled: Boolean = true, settleLimitMs: Long = 0L,
) {
    val context = LocalContext.current
    val currentPage by rememberUpdatedState(mediaIndex)
    val settled by rememberUpdatedState(mediaSettled)
    LaunchedEffect(postId, items) {
        if (items.size <= 1) return@LaunchedEffect
        withTimeoutOrNull(settleLimitMs) { snapshotFlow { settled }.first { it } }
        delay(VIEWER_SHARP_SETTLE_MS)
        warmViewerPageThumbnails(context, postId.source, items, currentPage)
    }
}

@Composable
internal fun rememberViewerPosterRequest(source: SourceKey, item: ViewerMediaOverviewItem): ImageRequest? =
    rememberViewerOverviewRequest(source, item, item.posterLocation)

@Composable
internal fun rememberViewerThumbnailRequest(source: SourceKey, item: ViewerMediaOverviewItem, decodeEdgePx: Int? = null): ImageRequest? =
    rememberViewerOverviewRequest(source, item, item.thumbnailLocation, decodeEdgePx)

@Composable
private fun rememberViewerOverviewRequest(
    source: SourceKey,
    item: ViewerMediaOverviewItem,
    location: String?,
    decodeEdgePx: Int? = null,
): ImageRequest? {
    val context = LocalContext.current
    return remember(context, location, item.kind, source, decodeEdgePx) {
        location?.let {
            buildViewerImageRequest(
                context, it, source,
                staticAnimatedWebPFrame = shouldDecodeStaticOverviewFrame(item.kind),
                targetWidthPx = decodeEdgePx,
                targetHeightPx = decodeEdgePx,
            )
        }
    }
}

@Composable
private fun ViewerOverviewBadge(kind: ViewerMediaKind, label: String, modifier: Modifier) {
    Row(modifier.background(Color.Black.copy(alpha = 0.72f)).padding(horizontal = 7.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (kind == ViewerMediaKind.VIDEO) Icon(Icons.Default.PlayArrow, null, tint = Color.White)
        Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}

internal fun shouldDecodeStaticOverviewFrame(kind: ViewerMediaKind): Boolean = !kind.isAnimatedImage

private val ViewerMediaKind.isAnimatedImage
    get() = this == ViewerMediaKind.ANIMATED_IMAGE || this == ViewerMediaKind.ANIMATED_WEBP

internal val ViewerMediaKind.overviewBadgeLabel: String?
    get() = when (this) {
        ViewerMediaKind.IMAGE -> null
        ViewerMediaKind.ANIMATED_IMAGE, ViewerMediaKind.ANIMATED_WEBP -> "Animated"
        ViewerMediaKind.GIF -> "GIF"
        ViewerMediaKind.UGOIRA -> "Ugoira"
        ViewerMediaKind.VIDEO -> "Video"
        ViewerMediaKind.UNKNOWN -> "Media"
    }

private val ViewerMediaKind.overviewAccessibilityLabel: String
    get() = when (this) {
        ViewerMediaKind.IMAGE -> "still image"
        ViewerMediaKind.ANIMATED_IMAGE, ViewerMediaKind.ANIMATED_WEBP -> "animated image"
        ViewerMediaKind.GIF -> "GIF"
        ViewerMediaKind.UGOIRA -> "Ugoira animation"
        ViewerMediaKind.VIDEO -> "video"
        ViewerMediaKind.UNKNOWN -> "media"
    }

data class ViewerMediaOverviewItem(
    val mediaIndex: Int,
    val media: ImageRef,
    val kind: ViewerMediaKind,
    val posterLocation: String?,
    val thumbnailLocation: String? = posterLocation,
)

fun viewerMediaOverviewItems(page: ViewerPageState): List<ViewerMediaOverviewItem> {
    val post = page.post
    return page.media.mapIndexed { index, state ->
        val media = state.ref
        val kind = state.kind
        val posterLocation = viewerMediaOverviewPosterLocation(post, media, kind)
        val thumbnail = media.thumbnailUrl?.takeIf {
            kind == ViewerMediaKind.IMAGE && media.localPath.isNullOrBlank() && it.isNotBlank()
        }
        ViewerMediaOverviewItem(
            mediaIndex = index,
            media = media,
            kind = kind,
            posterLocation = posterLocation,
            thumbnailLocation = thumbnail ?: posterLocation,
        )
    }
}

internal fun viewerOverviewAvailable(page: ViewerPageState?, series: ViewerSeries?): Boolean {
    val pages = page?.media?.size ?: 0
    return pages > 1 || (pages == 1 && series is ViewerSeries.Reading && page?.hasPendingGalleryMedia() == false)
}

private fun viewerMediaOverviewPosterLocation(post: Post, media: ImageRef, kind: ViewerMediaKind): String? {
    val mediaPoster = when (kind) {
        ViewerMediaKind.IMAGE -> overviewStillImageLocation(post, media)
        ViewerMediaKind.ANIMATED_IMAGE, ViewerMediaKind.ANIMATED_WEBP -> staticOverviewImageLocation(media)
        ViewerMediaKind.GIF,
        ViewerMediaKind.UGOIRA,
        ViewerMediaKind.VIDEO,
        ViewerMediaKind.UNKNOWN,
        -> null
    }
    if (mediaPoster != null) return mediaPoster
    if (media == post.preview) return null
    return staticOverviewImageLocation(post.stillPreview)
}

private fun staticOverviewImageLocation(ref: ImageRef): String? {
    if (mediaKind(ref) != PostMediaKind.IMAGE || isGifMediaRef(ref)) return null
    val locations = buildList {
        ref.localPath?.takeIf(String::isNotBlank)?.let(::add)
        addAll(ref.progressiveUrls.filter(String::isNotBlank))
        ref.url?.takeIf(String::isNotBlank)?.let(::add)
        addAll(ref.fallbackUrls.filter(String::isNotBlank))
    }.distinct()
    if (!ref.isAnimated) return locations.firstOrNull()
    return locations.firstOrNull { location -> isOverviewWebPImageLocation(ref, location) }
        ?: locations.firstOrNull(::isStaticOverviewImageLocation)
}

private fun overviewStillImageLocation(post: Post, media: ImageRef): String? {
    val primary = viewerPrefetchImageLocation(post, media)
    if (primary == null || primary == media.localPath || !isAvifLocation(media, primary)) return primary
    return overviewWebPImageLocation(media) ?: primary
}

private fun isAvifLocation(ref: ImageRef, location: String): Boolean =
    locationExtension(location) == "avif" || (location == ref.url && ref.normalizedMime() == "image/avif")

private fun overviewWebPImageLocation(ref: ImageRef): String? {
    val locations = buildList {
        ref.localPath?.takeIf(String::isNotBlank)?.let(::add)
        addAll(ref.progressiveUrls.filter(String::isNotBlank))
        ref.url?.takeIf(String::isNotBlank)?.let(::add)
        addAll(ref.fallbackUrls.filter(String::isNotBlank))
    }.distinct()
    return locations.firstOrNull { location -> isOverviewWebPImageLocation(ref, location) }
}

private fun isOverviewWebPImageLocation(ref: ImageRef, location: String): Boolean {
    if (locationExtension(location) == "webp") return true
    return ref.normalizedMime() == "image/webp" && (location == ref.localPath || location == ref.url)
}

private fun isStaticOverviewImageLocation(location: String): Boolean =
    locationExtension(location) in STATIC_OVERVIEW_IMAGE_EXTENSIONS

private fun locationExtension(location: String): String = location
    .substringBefore('?')
    .substringBefore('#')
    .substringAfterLast('.', missingDelimiterValue = "")
    .lowercase()

private fun ImageRef.normalizedMime(): String? = mime?.substringBefore(';')?.trim()?.lowercase()

private val STATIC_OVERVIEW_IMAGE_EXTENSIONS = setOf(
    "avif",
    "bmp",
    "heic",
    "heif",
    "jpeg",
    "jpg",
    "png",
)
