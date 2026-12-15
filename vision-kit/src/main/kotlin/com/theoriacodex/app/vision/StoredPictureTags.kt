package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.PictureVision
import com.theoriacodex.data.repository.PredictedTagCodec
import com.theoriacodex.data.repository.VisualSignatureRepository
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.PredictedTag

internal class StoredPictureTags(private val signatures: VisualSignatureRepository) {
    private val byPost = HashMap<PostId, List<PredictedTag>>()
    private var modelId: String? = null
    private var published: Map<PostId, List<PredictedTag>>? = null

    suspend fun load(modelId: String): Map<PostId, List<PredictedTag>> {
        val stored = signatures.predictedTags(modelId)
        byPost.clear()
        byPost.putAll(stored)
        this.modelId = modelId
        published = null
        return published()
    }

    suspend fun reconcile(modelId: String): Map<PostId, List<PredictedTag>> =
        if (modelId != this.modelId || signatures.predictedTagCount(modelId) != byPost.size) load(modelId) else published()

    fun wrote(visions: List<PictureVision>) {
        for (vision in visions) {
            val tags = vision.tags?.takeIf { vision.modelId == modelId }
            if (tags == null) byPost.remove(vision.postId) else byPost[vision.postId] = PredictedTagCodec.decode(PredictedTagCodec.encode(tags))
        }
        published = null
    }

    fun cleared() {
        byPost.clear()
        published = null
    }

    fun invalidate() {
        modelId = null
        published = null
    }

    private fun published(): Map<PostId, List<PredictedTag>> = published ?: byPost.toMap().also { published = it }
}
