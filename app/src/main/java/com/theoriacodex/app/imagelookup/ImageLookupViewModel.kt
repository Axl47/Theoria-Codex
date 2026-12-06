package com.theoriacodex.app.imagelookup

import android.graphics.Bitmap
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
    private val read: suspend (LookupPicture) -> IncomingPicture?,
    private val analyse: suspend (Bitmap) -> PictureResult,
    private val copies: suspend (hash: Long?, embedding: ByteArray?, embeddingModelId: String?) -> List<LibraryCopy>,
    private val resolve: suspend (PostId) -> Post?,
    private val baseRates: suspend () -> Map<String, Double>,
    private val modelId: () -> String?,
    scopeOverride: CoroutineScope? = null,
) : ViewModel() {
    private val lookup = SoleJob(scopeOverride ?: viewModelScope)
    private val mutableState = MutableStateFlow<ImageLookupState>(ImageLookupState.Idle)
    private var looking: LookupPicture? = null

    val state: StateFlow<ImageLookupState> = mutableState.asStateFlow()

    fun start(source: LookupPicture) {
        looking = source
        mutableState.value = ImageLookupState.Reading
        lookup.launchReplacing {
            val picture = read(source)
            if (picture == null) {
                publish(ImageLookupState.Unreadable)
                return@launchReplacing
            }
            val analysis = analyse(picture.bitmap)
            val analysed = analysis as? PictureResult.Analysed
            val matches = runCatchingPreservingCancellation { copies(picture.hash, analysed?.embedding, analysed?.let { modelId() }) }.getOrDefault(emptyList())
                .mapNotNull { copy -> runCatchingPreservingCancellation { resolve(copy.postId) }.getOrNull() }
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

    fun refresh() {
        if (mutableState.value != ImageLookupState.Idle) looking?.let(::start)
    }

    fun dismiss() {
        looking = null
        lookup.cancel()
        mutableState.value = ImageLookupState.Idle
    }

    private suspend fun publish(next: ImageLookupState) {
        currentCoroutineContext().ensureActive()
        mutableState.value = next
    }
}
