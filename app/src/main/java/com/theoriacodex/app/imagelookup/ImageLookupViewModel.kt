package com.theoriacodex.app.imagelookup

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.vision.PictureResult
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.LibraryCopy
import com.theoriacodex.domain.vision.PredictedTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal sealed interface ImageLookupState {
    data object Idle : ImageLookupState

    data object Reading : ImageLookupState

    data object Unreadable : ImageLookupState

    data class Found(
        val picture: Bitmap,
        val matches: List<Post>,
        val tags: List<LookupTag>,
        val tagsNeedModel: Boolean,
    ) : ImageLookupState
}

internal class ImageLookupViewModel(
    private val read: suspend (Uri) -> IncomingPicture?,
    private val analyse: suspend (Bitmap) -> PictureResult,
    private val copies: suspend (hash: Long?, embedding: ByteArray?, embeddingModelId: String?) -> List<LibraryCopy>,
    private val resolve: suspend (PostId) -> Post?,
    private val baseRates: () -> Map<String, Double>,
    private val modelId: () -> String?,
    scopeOverride: CoroutineScope? = null,
) : ViewModel() {
    private val lookup = SoleJob(scopeOverride ?: viewModelScope)
    private val mutableState = MutableStateFlow<ImageLookupState>(ImageLookupState.Idle)

    val state: StateFlow<ImageLookupState> = mutableState.asStateFlow()

    fun start(uri: Uri) {
        mutableState.value = ImageLookupState.Reading
        lookup.launchReplacing {
            val picture = read(uri)
            if (picture == null) {
                publish(ImageLookupState.Unreadable)
                return@launchReplacing
            }
            val analysis = analyse(picture.bitmap)
            val analysed = analysis as? PictureResult.Analysed
            val matches = runCatchingPreservingCancellation { copies(picture.hash, analysed?.embedding, analysed?.let { modelId() }) }.getOrDefault(emptyList())
                .map(LibraryCopy::postId)
                .distinct()
                .mapNotNull { id -> runCatchingPreservingCancellation { resolve(id) }.getOrNull() }
            publish(
                ImageLookupState.Found(
                    picture = picture.bitmap,
                    matches = matches,
                    tags = analysed?.let { lookupTags(it.tags, baseRates()) }.orEmpty(),
                    tagsNeedModel = analysis == PictureResult.Unavailable,
                ),
            )
        }
    }

    fun toggle(tag: PredictedTag) {
        mutableState.update { current -> if (current is ImageLookupState.Found) current.copy(tags = current.tags.toggled(tag)) else current }
    }

    fun dismiss() {
        lookup.cancel()
        mutableState.value = ImageLookupState.Idle
    }

    private suspend fun publish(next: ImageLookupState) {
        currentCoroutineContext().ensureActive()
        mutableState.value = next
    }
}
