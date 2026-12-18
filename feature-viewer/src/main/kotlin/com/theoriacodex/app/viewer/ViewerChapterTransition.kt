package com.theoriacodex.app.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.hasPendingGalleryMedia
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

internal data class ViewerChapterCardSpot(val postId: PostId, val mediaIndex: Int)

internal fun ViewerScreenConfig.hasChapterCard(page: ViewerPageState?, series: ViewerSeries?): Boolean =
    series is ViewerSeries.Reading && page != null && page.media.isNotEmpty() && !page.hasPendingGalleryMedia() &&
        readingModeOf(page, series) != GalleryReadingMode.VERTICAL

internal fun ViewerScreenState.showsChapterCard(frame: ViewerFrame): Boolean =
    chapterCard == ViewerChapterCardSpot(frame.selection.post.id, frame.selection.mediaIndex)

internal class ViewerMediaPagerPlan(val restingPage: Int, val pageCount: Int)

internal fun ViewerScreenConfig.mediaPagerPlan(
    page: ViewerPageState,
    units: ViewerUnits,
    postPage: Int,
    frame: ViewerFrame,
    screen: ViewerScreenState,
): ViewerMediaPagerPlan {
    val selected = units.unitOf(page.selectedMediaIndex.coerceIn(0, page.media.lastIndex))
    if (!hasChapterCard(page, frame.uiState.series)) return ViewerMediaPagerPlan(selected, units.count)
    val current = frame.navigation.currentIndex
    val resting = if (postPage < current || (postPage == current && screen.showsChapterCard(frame))) units.count else selected
    return ViewerMediaPagerPlan(resting, units.count + 1)
}

internal fun List<IntRange>.missingChaptersLabel(): String? {
    if (isEmpty()) return null
    val noun = if (size == 1 && first().first == first().last) "Missing chapter " else "Missing chapters "
    return noun + joinToString { if (it.first == it.last) "${it.first}" else "${it.first}–${it.last}" }
}

@Composable
internal fun ViewerChapterCard(finished: Post, next: Post?, series: ViewerSeries.Reading, modifier: Modifier = Modifier) {
    fun name(post: Post) = series.chapters[post.id]?.name ?: post.title ?: post.id.source.displayName()
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ViewerChapterPanel {
            ViewerChapterCaption("Finished")
            ViewerChapterTitle(name(finished))
            val section = Modifier.padding(top = 12.dp)
            if (next == null) ViewerChapterCaption("No next chapter", section) else {
                ViewerChapterCaption("Next", section)
                ViewerChapterTitle(name(next))
                ViewerMissingChapters(series.chapters[next.id]?.missingBefore.orEmpty(), section)
            }
        }
    }
}

@Composable
internal fun ViewerChapterPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.padding(horizontal = 24.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.08f)).padding(16.dp),
    ) { content() }
}

@Composable
internal fun ViewerChapterCaption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun ViewerChapterTitle(text: String) {
    Text(
        text, color = Color.White, style = MaterialTheme.typography.titleSmall,
        maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun ViewerMissingChapters(missing: List<IntRange>, modifier: Modifier = Modifier) {
    val label = missing.missingChaptersLabel() ?: return
    Text(label, modifier, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
}
