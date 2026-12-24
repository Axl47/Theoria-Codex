package com.theoriacodex.app.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post

@Immutable
internal data class ViewerSpreadPartner(val media: ImageRef, val key: ViewerMediaKey, val events: ViewerRendererEvents, val loadGeneration: Long)

@Immutable
internal data class ViewerSpread(val partner: ViewerSpreadPartner, val aspectRatios: List<Float>, val rightToLeft: Boolean) {
    val aspectRatio: Float get() = aspectRatios.sum()
}

internal fun spreadRatios(page: ViewerPageState, first: Int, second: Int): List<Float> =
    listOf(first, second).map { page.media[it].shape?.aspectRatio ?: UNKNOWN_PAGE_ASPECT_RATIO }

private const val UNKNOWN_PAGE_ASPECT_RATIO = 0.7f

@Composable
internal fun ViewerPageImages(
    post: Post,
    media: ImageRef,
    key: ViewerMediaKey,
    animated: Boolean,
    spread: ViewerSpread?,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    imageSession: ViewerImageSession,
    modifier: Modifier,
    onRequestMediaRecovery: ViewerMediaRecoveryRequest?,
    onDecodedMotion: (Boolean?) -> Unit,
    awaitsVideo: Boolean = false,
) {
    val lead = SpreadHalf(media, key, events, controls, spread?.aspectRatios?.first() ?: 1f, onDecodedMotion)
    val halves = spread?.halves(lead, controls) ?: listOf(lead)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(if (spread == null) Modifier.fillMaxSize() else modifier.aspectRatio(spread.aspectRatio)) {
            halves.forEach { half ->
                key(half.key) {
                    Box(Modifier.weight(half.aspectRatio).fillMaxHeight()) {
                        ViewerImageRenderer(
                            post = post, media = half.media, key = half.key, animated = animated, modifier = Modifier.fillMaxSize(),
                            mediaModifier = if (spread == null) modifier else Modifier.fillMaxSize(), controls = half.controls,
                            events = half.events, imageSession = imageSession,
                            onImageRecovery = onRequestMediaRecovery?.let { recovery -> recovery::ask },
                            onDecodedMotion = half.onDecodedMotion, awaitsVideo = awaitsVideo,
                            description = pageDescription(post, half.key, spread),
                        )
                    }
                }
            }
        }
    }
}

private fun ViewerSpread.halves(lead: SpreadHalf, controls: ViewerRendererControls): List<SpreadHalf> {
    val other = SpreadHalf(
        partner.media, partner.key, partner.events, controls.copy(loadGeneration = partner.loadGeneration), aspectRatios.last(), {},
    )
    return if (rightToLeft) listOf(other, lead) else listOf(lead, other)
}

private fun pageDescription(post: Post, key: ViewerMediaKey, spread: ViewerSpread?): String {
    val title = post.title ?: post.id.sourcePostId
    return if (spread == null) title else "$title, page ${key.mediaIndex + 1}"
}

private class SpreadHalf(
    val media: ImageRef,
    val key: ViewerMediaKey,
    val events: ViewerRendererEvents,
    val controls: ViewerRendererControls,
    val aspectRatio: Float,
    val onDecodedMotion: (Boolean?) -> Unit,
)
