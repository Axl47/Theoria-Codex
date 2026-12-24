package com.theoriacodex.app.settings

import com.theoriacodex.app.ui.components.ProvideFeedMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.app.media.PostFormat
import com.theoriacodex.app.media.stillPreview
import com.theoriacodex.app.search.CardMediaFrame
import com.theoriacodex.app.statistics.WrappedFeaturedPost
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.app.ui.components.FeedPostCard
import com.theoriacodex.app.viewer.decodeViewerPostId
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal object StatsPalette {
    val Browsing = Color(0xFF5A99DD)
    val Watching = Color(0xFFCC689C)
    val Codex = Color(0xFFA58C3A)
    val Reading = Color(0xFF22A39A)
    val Anime = Color(0xFF8E7FE0)
    val Other = Color(0xFF6F7A8C)
}

internal val PostFormat.wrappedLabel: String
    get() = when (this) {
        PostFormat.STILL -> "Stills"
        PostFormat.VIDEO -> "Videos"
        PostFormat.ANIMATED -> "Animated"
        PostFormat.GALLERY -> "Galleries"
    }

internal val PostFormat.wrappedColor: Color
    get() = when (this) {
        PostFormat.STILL -> StatsPalette.Browsing
        PostFormat.VIDEO -> StatsPalette.Watching
        PostFormat.ANIMATED -> StatsPalette.Anime
        PostFormat.GALLERY -> StatsPalette.Codex
    }

internal fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

internal fun percentOf(part: Long, total: Long): Int = if (total <= 0L) 0 else ((part * 100L + total / 2L) / total).toInt()

internal fun plural(count: Number, one: String, many: String = "${one}s"): String = if (count.toLong() == 1L) one else many

internal fun wrappedPostId(featured: WrappedFeaturedPost): PostId? = featured.post?.id ?: decodeViewerPostId(featured.key)

internal fun wrappedOpenAction(
    posts: List<WrappedFeaturedPost>,
    index: Int,
    onOpenPosts: (List<PostId>, Int) -> Unit,
): (() -> Unit)? {
    val target = posts.getOrNull(index)?.let(::wrappedPostId) ?: return null
    val ids = posts.mapNotNull(::wrappedPostId).distinct()
    val targetIndex = ids.indexOf(target).takeIf { it >= 0 } ?: return null
    return { onOpenPosts(ids, targetIndex) }
}

internal fun wrappedOpenPostsAction(
    posts: List<Post>,
    index: Int,
    onOpenPosts: (List<PostId>, Int) -> Unit,
): (() -> Unit)? {
    val target = posts.getOrNull(index)?.id ?: return null
    val ids = posts.map(Post::id).distinct()
    val targetIndex = ids.indexOf(target).takeIf { it >= 0 } ?: return null
    return { onOpenPosts(ids, targetIndex) }
}

internal fun LocalDate.wrappedShortDate(): String = format(DateTimeFormatter.ofPattern("MMM d"))

@Composable
internal fun formatCount(value: Number): String {
    val locale = LocalConfiguration.current.locales[0]
    return "%,d".format(locale, value.toLong())
}

@Composable
internal fun WrappedSlideColumn(content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    ProvideFeedMotion(scroll) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = WrappedGutter, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
internal fun WrappedSlideTitle(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = color)
}

@Composable
internal fun WrappedHero(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.displayMedium.tabular(),
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
internal fun WrappedCaption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun WrappedHairlineRow(label: String, value: String) {
    Column {
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                Modifier.padding(start = 12.dp),
                style = MaterialTheme.typography.bodyMedium.tabular(),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun WrappedStatTile(value: String, label: String, modifier: Modifier = Modifier, accent: Color = MaterialTheme.colorScheme.onSurface) {
    Column(
        modifier.clip(WrappedTileShape).background(MaterialTheme.colorScheme.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(value, style = MaterialTheme.typography.headlineSmall.tabular(), color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun WrappedSegmentedBar(segments: List<Pair<Color, Long>>) {
    val visible = segments.filter { it.second > 0L }
    if (visible.isEmpty()) return
    Row(Modifier.fillMaxWidth().height(10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        visible.forEach { (color, value) ->
            Box(Modifier.weight(value.toFloat()).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(color))
        }
    }
}

@Composable
internal fun WrappedLedgerRow(color: Color, label: String, value: String, percent: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium.tabular())
        Text(
            "$percent%",
            Modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.bodyMedium.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun WrappedMeter(fraction: Float, color: Color) {
    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color))
    }
}

@Composable
internal fun WrappedStillImage(post: Post, modifier: Modifier = Modifier, shape: Shape = WrappedMediaShape) {
    val context = LocalContext.current
    val model = remember(context, post.id, post.preview) {
        val still = post.stillPreview
        still.localPath?.let(::File) ?: still.url?.let { url ->
            MediaRequestFactory.imageRequest(
                context, url, post.id.source, crossfade = true, staticAnimatedWebPFrame = true,
                targetWidthPx = STILL_TARGET_PX, targetHeightPx = STILL_TARGET_PX,
            )
        }
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
    )
}

@Composable
internal fun WrappedPostMedia(
    featured: WrappedFeaturedPost,
    environment: FeedCardEnvironment,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    shape: Shape = WrappedMediaShape,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
) {
    val post = featured.post
    if (post != null) {
        WrappedLivePost(post, environment, onClick, modifier, shape, recoverPostMedia)
        return
    }
    val fallback = featured.fallbackThumbnailPath?.let(::File)
    Box(
        modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        if (fallback != null) {
            AsyncImage(fallback, contentDescription = featured.label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
internal fun WrappedLivePost(
    post: Post,
    environment: FeedCardEnvironment,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    shape: Shape = WrappedMediaShape,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
) {
    Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)) {
        FeedPostCard(
            post = post,
            environment = environment,
            onClick = onClick,
            onLongPress = null,
            showTitle = false,
            likeEnabled = false,
            refreshOnPreviewError = true,
            recoverPostMedia = recoverPostMedia,
            mediaFrame = CardMediaFrame.Bare,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

internal val WrappedGutter = 24.dp
internal val WrappedMediaShape = RoundedCornerShape(12.dp)
internal val WrappedTileShape = RoundedCornerShape(14.dp)
private const val STILL_TARGET_PX = 480
