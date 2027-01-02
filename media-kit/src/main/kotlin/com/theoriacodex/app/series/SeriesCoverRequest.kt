package com.theoriacodex.app.series

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers

val LocalSeriesCovers = staticCompositionLocalOf { SeriesCovers.Stored }

@Composable
fun rememberSeriesCoverRequest(
    series: Series,
    targetWidthPx: Int = COVER_WIDTH_PX,
    targetHeightPx: Int = COVER_HEIGHT_PX,
): ImageRequest? {
    val context = LocalContext.current
    val covers = LocalSeriesCovers.current
    return remember(context, covers, series.id, series.coverUrl, targetWidthPx, targetHeightPx) {
        covers.address(series)?.let { url ->
            MediaRequestFactory.imageRequest(
                context,
                url,
                series.id.source,
                crossfade = true,
                allowHardware = true,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
            )
        }
    }
}

private const val COVER_WIDTH_PX = 480
private const val COVER_HEIGHT_PX = 720
