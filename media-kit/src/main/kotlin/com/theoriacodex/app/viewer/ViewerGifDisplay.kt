package com.theoriacodex.app.viewer

import androidx.compose.ui.graphics.ImageBitmap
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class ViewerGifSource(val attempt: Long, val transferId: Long)

class ViewerGifDecoded<T : Any> internal constructor(val value: T, val source: ViewerGifSource)

internal class ViewerGifShown(val source: ViewerGifSource?, val frame: ImageBitmap?)

class ViewerGifDisplay(private val start: MediaStart?) {
    private val shown = MutableStateFlow<ViewerGifShown?>(null)
    @Volatile private var rejected: ViewerGifSource? = null

    internal val latest: StateFlow<ViewerGifShown?> = shown

    @Synchronized
    fun published(source: ViewerGifSource?, frame: ImageBitmap, moved: Boolean, partial: Boolean) {
        val first = shown.value == null
        shown.value = ViewerGifShown(source, frame)
        when {
            first -> start?.firstFrame(fromPrefix = partial)
            moved -> start?.firstMotion()
        }
        if (source != null && source == rejected) start?.streamRejection = MediaStreamRejection.AFTER_FIRST_FRAME
    }

    @Synchronized
    internal fun streaming() {
        rejected = null
        start?.streamRejection = null
    }

    @Synchronized
    internal fun rejected(source: ViewerGifSource) {
        if (rejected == source) return
        rejected = source
        start?.streamRejection = if (hasShown(source)) MediaStreamRejection.AFTER_FIRST_FRAME else MediaStreamRejection.BEFORE_FIRST_FRAME
    }

    fun frameFor(source: ViewerGifSource?): ImageBitmap? = shown.value?.takeIf { source != null && it.source == source }?.frame

    internal fun hasShown(source: ViewerGifSource): Boolean = shown.value?.source == source

    internal fun releaseAttempt(attempt: Long) {
        shown.update { current -> if (current?.source?.attempt == attempt) ViewerGifShown(current.source, null) else current }
    }
}
