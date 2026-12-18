package com.theoriacodex.app.viewer

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.media.viewerMediaDeliveryPlan
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Stable
internal class VerticalPageShapes(fallback: Float) {
    private val shapes = HashMap<Int, MutableFloatState>()

    var latest: Float = fallback
        private set

    fun shape(index: Int): Float? = state(index).floatValue.takeUnless { it.isNaN() }

    fun known(index: Int): Boolean = shape(index) != null

    fun measured(index: Int, width: Int, height: Int) {
        if (width > 0 && height > 0 && !known(index)) set(index, width.toFloat() / height)
    }

    fun painted(index: Int, width: Float, height: Float) {
        if (width > 0f && height > 0f) set(index, width / height)
    }

    private fun set(index: Int, shape: Float) {
        state(index).floatValue = shape
        latest = shape
    }

    private fun state(index: Int) = shapes.getOrPut(index) { mutableFloatStateOf(Float.NaN) }
}

@Composable
internal fun VerticalPageSizes(post: Post, pages: List<ViewerMediaState>, selected: Int, shapes: VerticalPageShapes) {
    val context = LocalContext.current.applicationContext
    val located = remember(pages) { pages.map { it.ref to it.displayLocation } }
    LaunchedEffect(shapes, post, located, selected) {
        for (index in located.indices.sortedBy { abs(it - selected) }) {
            if (shapes.known(index)) continue
            val (ref, displayLocation) = located[index]
            val size = withContext(Dispatchers.IO) { readViewerPageSize(context, post, ref, displayLocation) } ?: continue
            shapes.measured(index, size.width, size.height)
        }
    }
}

private fun readViewerPageSize(context: Context, post: Post, ref: ImageRef, displayLocation: String?) =
    (listOfNotNull(displayLocation) + viewerMediaDeliveryPlan(post, ref).candidates.filterNot { it.previewFallback }.map { it.location })
        .distinct()
        .firstNotNullOfOrNull { location -> readViewerImageSize(context, location) }
