package com.theoriacodex.app.statistics

import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private const val MAX_RECAP_TAGS = 10
private const val MAX_RECAP_TAG_CHARS = 80
private const val MAX_RECAP_CREATOR_CHARS = 120
private val RECAP_MONTHS = 1..12

@Serializable
data class StatsShareRecap(
    @SerialName("peakMonth") val peakMonth: Int? = null,
    @SerialName("topTags") val topTags: List<String>? = null,
    @SerialName("topCreator") val topCreator: String? = null,
    @SerialName("topSource") val topSource: String? = null,
)

data class StatsShareRecapInputs(
    val codexItems: List<CodexItem> = emptyList(),
    val postsById: Map<PostId, Post> = emptyMap(),
)

internal fun buildStatsShareRecap(
    year: Int,
    inputs: Map<String, StatsShareRecapInputs>,
    includedProfileIds: Set<String>,
    excludedCodexKeys: Set<String> = emptySet(),
    excludedPostKeys: Set<String> = emptySet(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): StatsShareRecap? {
    val included = inputs.filterKeys { it in includedProfileIds }
    val items = included.flatMap { (profileId, input) ->
        input.codexItems.filter { item ->
            profileCodexShareKey(profileId, item.codexId) !in excludedCodexKeys && statisticsPostKey(item.postId) !in excludedPostKeys
        }
    }
    val surviving = items.mapTo(HashSet(), CodexItem::postId)
    val posts = included.values.flatMap { it.postsById.entries }.filter { it.key in surviving }.associate { it.toPair() }
    val highlights = wrappedSavedHighlights(year, items, posts, zoneId)
    return sanitizedRecap(
        StatsShareRecap(
            peakMonth = highlights.peakMonth?.value,
            topTags = highlights.topTags,
            topCreator = highlights.topCreator,
            topSource = highlights.topSource?.id,
        ),
    )
}

internal fun recapSaveCounts(inputs: StatsShareRecapInputs?, excludedPostKeys: Set<String>): Map<String, Int> =
    inputs?.codexItems.orEmpty().filter { statisticsPostKey(it.postId) !in excludedPostKeys }
        .distinctBy { it.codexId to it.postId }.groupingBy(CodexItem::codexId).eachCount()

internal fun recapSavedPostLabels(codexId: String, inputs: StatsShareRecapInputs?): Map<String, String> {
    if (inputs == null) return emptyMap()
    return inputs.codexItems.filter { it.codexId == codexId }.sortedByDescending(CodexItem::savedAtEpochMs).associate { item ->
        val key = statisticsPostKey(item.postId)
        key to (inputs.postsById[item.postId]?.title?.takeIf(String::isNotBlank) ?: key)
    }
}

internal fun sanitizedRecap(recap: StatsShareRecap): StatsShareRecap? = StatsShareRecap(
    peakMonth = recap.peakMonth?.takeIf { it in RECAP_MONTHS },
    topTags = recap.topTags.orEmpty().map { it.cleanText(MAX_RECAP_TAG_CHARS) }.filter(String::isNotEmpty)
        .distinctBy(String::lowercase).take(MAX_RECAP_TAGS).ifEmpty { null },
    topCreator = recap.topCreator?.cleanText(MAX_RECAP_CREATOR_CHARS)?.takeIf(String::isNotEmpty),
    topSource = recap.topSource?.let(SourceKey::parse)?.takeIf { it in SourceKey.builtIns }?.id,
).takeUnless { it == StatsShareRecap() }

internal data class ComparedRecap(
    val sharedTags: List<String>,
    val yourPeakMonth: Int?,
    val theirPeakMonth: Int?,
    val yourTopCreator: String?,
    val theirTopCreator: String?,
    val yourTopSource: SourceKey?,
    val theirTopSource: SourceKey?,
)

internal fun compareRecaps(yours: StatsShareRecap?, theirs: StatsShareRecap?): ComparedRecap? {
    if (yours == null && theirs == null) return null
    val theirTokens = theirs?.topTags.orEmpty().mapTo(HashSet(), ::normalizeMatchToken)
    return ComparedRecap(
        sharedTags = yours?.topTags.orEmpty().filter { normalizeMatchToken(it) in theirTokens },
        yourPeakMonth = yours?.peakMonth,
        theirPeakMonth = theirs?.peakMonth,
        yourTopCreator = yours?.topCreator,
        theirTopCreator = theirs?.topCreator,
        yourTopSource = yours?.topSource?.let(SourceKey::parse),
        theirTopSource = theirs?.topSource?.let(SourceKey::parse),
    )
}
