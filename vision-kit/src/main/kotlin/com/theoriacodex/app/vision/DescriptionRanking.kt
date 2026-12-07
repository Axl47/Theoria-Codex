package com.theoriacodex.app.vision

import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.tags.PhraseTags
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlin.math.sqrt

internal object DescriptionRanking {
    const val FLOOR = 0.20f
    const val TAG_WEIGHT = 3f
    private const val SHOWN_SHARE = 0.02
    private const val SHOWN_MIN = 50
    private const val SHOWN_MAX = 300

    fun shown(searched: Int): Int = (searched * SHOWN_SHARE).toInt().coerceIn(SHOWN_MIN, SHOWN_MAX)

    fun tagTerm(phrase: String, tags: PredictedTagIndex): Map<PostId, Float> {
        val words = PhraseTags(phrase)
        val matching = tags.baseRates.keys.filterTo(HashSet(), words::matches)
        if (matching.isEmpty()) return emptyMap()
        return buildMap {
            tags.byPost.forEach { (post, predictions) ->
                val sum = predictions.sumOf { if (normalizeMatchToken(it.tag) in matching) it.score.toDouble() else 0.0 }
                if (sum > 0) put(post, (sum / matching.size).toFloat())
            }
        }
    }

    fun scores(cosines: Map<PostId, Float>, tagTerm: Map<PostId, Float>): Map<PostId, Float> {
        if (cosines.isEmpty()) return emptyMap()
        val mean = cosines.values.sumOf { it.toDouble() } / cosines.size
        val spread = sqrt(cosines.values.sumOf { (it - mean) * (it - mean) } / cosines.size)
        return buildMap {
            cosines.forEach { (post, cosine) ->
                if (cosine < FLOOR) return@forEach
                val z = if (spread > 0) (cosine - mean) / spread else 0.0
                put(post, (z + TAG_WEIGHT * (tagTerm[post] ?: 0f)).toFloat())
            }
        }
    }
}
