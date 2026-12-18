package com.theoriacodex.app.viewer

import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.request.SuccessResult
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal data class ViewerSharpSource(val data: Any, val diskCacheKey: String?, val baseWidth: Int, val baseHeight: Int)

internal fun viewerSharpSource(result: SuccessResult): ViewerSharpSource? {
    val bitmap = (result.drawable as? BitmapDrawable)?.bitmap?.takeIf { result.isSampled } ?: return null
    return ViewerSharpSource(result.request.data, result.diskCacheKey, bitmap.width, bitmap.height)
}

@Composable
internal fun ViewerSharpLayer(source: ViewerSharpSource, list: LazyListState, index: Int, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var width by remember { mutableIntStateOf(0) }
    val windows = remember(source, list, index, lifecycle) {
        ViewerSharpWindows<ViewerSharpRows> { it.bitmap.asAndroidBitmap().recycle() }
    }
    LaunchedEffect(windows) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { viewerNeedsSharpWindow(source.baseWidth, Int.MAX_VALUE, width.toFloat()) }.first { it }
            var region: ViewerRegionImage? = null
            try {
                withContext(Dispatchers.IO) { region = ViewerRegionImage.open(context, source.data, source.diskCacheKey) }
                val image = region?.takeIf { viewerNeedsSharpWindow(source.baseWidth, it.width, Float.MAX_VALUE) }
                    ?: return@repeatOnLifecycle
                val wanted = { list.sharpWindow(index, windows.window, image, width, source.baseWidth) }
                windows.follow(snapshotFlow(wanted), wanted, sharpDecodes) { window ->
                    image.decode(window)?.let { ViewerSharpRows(image.width, image.height, it.asImageBitmap()) }
                }
            } finally {
                windows.clear()
                region?.close()
            }
        }
    }
    Canvas(modifier.onSizeChanged { width = it.width }) {
        val (window, rows) = windows.shown ?: return@Canvas
        val fit = minOf(size.width / source.baseWidth, size.height / source.baseHeight)
        val across = source.baseWidth * fit
        val down = source.baseHeight * fit
        translate((size.width - across) / 2f, (size.height - down) / 2f) {
            scale(across / rows.sourceWidth, down / rows.sourceHeight, Offset.Zero) {
                drawImage(
                    rows.bitmap, dstOffset = IntOffset(0, window.rows.first),
                    dstSize = IntSize(rows.sourceWidth, window.rows.last - window.rows.first + 1),
                )
            }
        }
    }
}

internal class ViewerSharpWindows<T : Any>(private val release: (T) -> Unit) : RememberObserver {
    var shown by mutableStateOf<Pair<ViewerSharpWindow, T>?>(null)
        private set

    val window get() = shown?.first

    suspend fun follow(changes: Flow<*>, wanted: () -> ViewerSharpWindow?, decoding: CoroutineContext, decode: (ViewerSharpWindow) -> T?) {
        changes.conflate().first {
            val next = wanted()
            if (next == null) clear()
            next != null && next != window && !replace(next, decoding, decode)
        }
        clear()
    }

    fun clear() = show(null)

    private suspend fun replace(next: ViewerSharpWindow, decoding: CoroutineContext, decode: (ViewerSharpWindow) -> T?): Boolean {
        var decoded: T? = null
        try {
            withContext(decoding) { decoded = decode(next) }
            val image = decoded ?: return false
            show(next to image)
            decoded = null
            return true
        } finally {
            decoded?.let(release)
        }
    }

    private fun show(next: Pair<ViewerSharpWindow, T>?) {
        val replaced = shown
        shown = next
        replaced?.let { release(it.second) }
    }

    override fun onRemembered() = Unit

    override fun onForgotten() = clear()

    override fun onAbandoned() = clear()
}

private data class ViewerSharpRows(val sourceWidth: Int, val sourceHeight: Int, val bitmap: ImageBitmap)

private fun LazyListState.sharpWindow(
    index: Int, held: ViewerSharpWindow?, image: ViewerRegionImage, width: Int, baseWidth: Int,
): ViewerSharpWindow? {
    val viewport = layoutInfo
    val page = viewport.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
    return viewerSharpWindow(
        held, image.width, image.height, baseWidth, width.toFloat(), page.size.toFloat(),
        viewportTop = (viewport.viewportStartOffset - page.offset).toFloat(),
        viewportBottom = (viewport.viewportEndOffset - page.offset).toFloat(),
    )
}

private val sharpDecodes = Dispatchers.IO.limitedParallelism(2)
