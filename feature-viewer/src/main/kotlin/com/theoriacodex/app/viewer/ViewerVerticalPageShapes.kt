package com.theoriacodex.app.viewer

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.media.viewerMediaDeliveryPlan
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal class VerticalPageShapes(fallback: Float) {
    private val shapes = HashMap<Int, MutableFloatState>()

    var latest: Float = fallback
        private set

    fun shape(index: Int): Float? = state(index).floatValue.takeUnless { it.isNaN() }

    fun known(index: Int): Boolean = shape(index) != null

    fun measured(index: Int, width: Int, height: Int) {
        if (width > 0 && height > 0 && !known(index)) state(index).floatValue = width.toFloat() / height
    }

    fun declared(refs: List<ImageRef>) =
        refs.forEachIndexed { index, ref -> measured(index, ref.width ?: 0, ref.height ?: 0) }

    fun painted(index: Int, width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        val held = shape(index)
        if (held == null || minOf(abs(width - held * height), abs(height - width / held)) > PAINT_ROUNDING_PX) state(index).floatValue = width / height
        latest = checkNotNull(shape(index))
    }

    private fun state(index: Int) = shapes.getOrPut(index) { mutableFloatStateOf(Float.NaN) }
}

@Composable
internal fun VerticalPageSizes(post: Post, pages: List<ViewerMediaState>, selected: Int, shapes: VerticalPageShapes) {
    val context = LocalContext.current.applicationContext
    val refs = remember(pages) { pages.map { it.ref } }
    val centre by rememberUpdatedState(selected)
    LaunchedEffect(shapes, post, refs) {
        shapes.declared(refs)
        val locations = withContext(Dispatchers.IO) { refs.map { ref -> viewerPageLocations(post, ref) } }
        val untried = locations.indices.toMutableSet()
        suspend fun read(indices: List<Int>) {
            for (batch in indices.filterNot(shapes::known).chunked(READ_BATCH)) {
                val sizes = withContext(Dispatchers.IO) { batch.map { index -> readViewerPageSize(context, locations[index]) } }
                batch.zip(sizes) { index, size -> size?.let { shapes.measured(index, it.width, it.height) } }
                untried -= batch.toSet()
            }
            untried -= indices.toSet()
        }
        snapshotFlow { centre }.collectLatest { target ->
            val window = ((target - VIEWER_PREFETCH_LEFT_COUNT)..(target + VIEWER_VERTICAL_PREFETCH_RIGHT_COUNT)).filter { it in locations.indices }
            read((untried + window).sortedBy { abs(it - target) })
            repeat(WINDOW_REREADS) {
                delay(WINDOW_REREAD_MS)
                read(window.filterNot(shapes::known).sortedBy { abs(it - target) })
            }
        }
    }
}

private fun viewerPageLocations(post: Post, ref: ImageRef): List<String> {
    val candidates = viewerMediaDeliveryPlan(post, ref).candidates
    val own = candidates.firstOrNull()?.ref
    return candidates.filter { it.ref == own && !it.previewFallback }.map { it.location }
}

private fun readViewerPageSize(context: Context, locations: List<String>) =
    locations.firstNotNullOfOrNull { location -> readViewerImageSize(context, location) }

private const val PAINT_ROUNDING_PX = 1.5f
private const val READ_BATCH = 8
private const val WINDOW_REREADS = 10
private const val WINDOW_REREAD_MS = 1_000L
