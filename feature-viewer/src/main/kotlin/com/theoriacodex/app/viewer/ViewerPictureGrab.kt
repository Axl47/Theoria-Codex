package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.scale
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.SuccessResult
import com.theoriacodex.app.media.viewerMediaDeliveryPlan
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val LocalPictureLookUp = staticCompositionLocalOf<((ByteArray) -> Unit)?> { null }

internal class ViewerPictureGrabber(
    private val job: SoleJob,
    private val page: suspend (Post, ImageRef) -> Bitmap?,
    private val frame: suspend (ViewerMediaKey) -> Bitmap?,
    private val lookUp: (ByteArray) -> Unit,
    private val failed: (String) -> Unit,
    private val encoding: CoroutineDispatcher = Dispatchers.Default,
) {
    fun grab(series: ViewerSeries, post: Post, media: ImageRef?) {
        job.launchReplacing {
            val picture = when (series) {
                is ViewerSeries.Reading -> media?.let { page(post, it) }
                is ViewerSeries.Watching -> frame(ViewerMediaKey(post.id, mediaIndex = 0))
            }
            val png = picture?.let { withContext(encoding) { it.lookUpPng() } }
            when {
                png != null -> lookUp(png)
                series is ViewerSeries.Watching -> failed("Couldn't capture this frame")
                else -> failed("Couldn't capture this page")
            }
        }
    }

    fun cancel() = job.cancel()
}

@Composable
internal fun rememberViewerPictureGrabber(positions: ViewerVideoPositions, dismissing: Boolean): ViewerPictureGrabber? {
    val lookUp = LocalPictureLookUp.current ?: return null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val grabber = remember(scope, positions, lookUp, context) {
        ViewerPictureGrabber(
            SoleJob(scope),
            page = { post, media -> cachedPagePicture(context, post, media) },
            frame = { key -> positions.grabFrame(key)?.asAndroidBitmap() },
            lookUp = lookUp,
            failed = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
        )
    }
    DisposableEffect(grabber) { onDispose(grabber::cancel) }
    LaunchedEffect(grabber, dismissing) { if (dismissing) grabber.cancel() }
    return grabber
}

internal fun pageGrabLocations(post: Post, media: ImageRef): List<String> {
    if (media == post.preview) return emptyList()
    return viewerMediaDeliveryPlan(post, media).candidates.filter { it.ref == media }.map { it.location }
}

internal suspend fun cachedPagePicture(context: Context, post: Post, media: ImageRef): Bitmap? =
    pageGrabLocations(post, media).asSequence()
        .firstNotNullOfOrNull { location ->
            val request = buildViewerImageRequest(context, location, post.id.source, targetWidthPx = GRAB_EDGE_PX, targetHeightPx = GRAB_EDGE_PX)
                .newBuilder()
                .allowHardware(false)
                .networkCachePolicy(CachePolicy.DISABLED)
                .build()
            runCatchingPreservingCancellation { (context.imageLoader.execute(request) as? SuccessResult)?.drawable?.toBitmap() }.getOrNull()
        }

private fun Bitmap.lookUpPng(): ByteArray? {
    val factor = minOf(1f, GRAB_EDGE_PX / max(width, height).toFloat())
    val bounded = if (factor < 1f) scale(max(1, (width * factor).roundToInt()), max(1, (height * factor).roundToInt())) else this
    val out = ByteArrayOutputStream()
    return if (bounded.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) out.toByteArray() else null
}

private const val GRAB_EDGE_PX = 1_080
private const val PNG_QUALITY = 100
