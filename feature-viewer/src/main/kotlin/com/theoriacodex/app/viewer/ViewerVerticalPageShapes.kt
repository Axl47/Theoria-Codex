package com.theoriacodex.app.viewer

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

@Stable
internal class VerticalPageShapes(fallback: Float) {
    private val shapes = HashMap<Int, MutableFloatState>()

    var latest: Float = fallback
        private set

    fun shape(index: Int): Float? = state(index).floatValue.takeUnless { it.isNaN() }

    fun known(index: Int): Boolean = shape(index) != null

    fun measured(index: Int, width: Int, height: Int) {
        if (width > 0 && height > 0 && !known(index)) state(index).floatValue = width.toFloat() / height
    }

    fun painted(index: Int, width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        state(index).floatValue = width / height
        latest = width / height
    }

    private fun state(index: Int) = shapes.getOrPut(index) { mutableFloatStateOf(Float.NaN) }
}

@Composable
internal fun VerticalPageSizes(post: Post, pages: List<ViewerMediaState>, selected: Int, shapes: VerticalPageShapes) {
    val context = LocalContext.current.applicationContext
    val refs = remember(pages) { pages.map { it.ref } }
    val centre by rememberUpdatedState(selected)
    LaunchedEffect(shapes, post, refs) {
        val locations = withContext(Dispatchers.IO) { refs.map { ref -> viewerPageLocations(post, ref) } }
        val untried = locations.indices.toMutableSet()
        snapshotFlow { centre }.collectLatest { centre ->
            val prefetched = (centre - VIEWER_PREFETCH_LEFT_COUNT)..(centre + VIEWER_VERTICAL_PREFETCH_RIGHT_COUNT)
            val due = (untried + prefetched.filter { it in locations.indices }).sortedBy { abs(it - centre) }
            for (index in due) {
                if (!shapes.known(index)) {
                    val size = withContext(Dispatchers.IO) { readViewerPageSize(context, locations[index]) }
                    size?.let { shapes.measured(index, it.width, it.height) }
                }
                untried -= index
            }
        }
    }
}

private fun viewerPageLocations(post: Post, ref: ImageRef): List<String> =
    viewerMediaDeliveryPlan(post, ref).candidates.filterNot { it.previewFallback }.map { it.location }

private fun readViewerPageSize(context: Context, locations: List<String>) =
    locations.firstNotNullOfOrNull { location -> readViewerImageSize(context, location) }
