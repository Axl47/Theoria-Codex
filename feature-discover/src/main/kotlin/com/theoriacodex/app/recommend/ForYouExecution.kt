package com.theoriacodex.app.recommend

import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.media.isAnimatedPost
import com.theoriacodex.app.triage.HideRules
import com.theoriacodex.app.triage.hideRules
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ForYouFeedRequest(
    val settings: AppSettings,
    val availableSources: List<SourceKey>,
    val selectedSources: Set<SourceKey>,
    val sortMode: SortMode,
    val media: ForYouMedia = ForYouMedia.Any,
    val codex: CodexLaneSeed? = null,
    val snoozed: Set<ForYouLaneDialKey> = emptySet(),
) {
    internal val plannedSources = availableSources.filter { selectedSources.isEmpty() || it in selectedSources }
}

enum class ForYouMedia(internal val key: String) {
    Any("false"),
    Animated("true"),
    Stills("stills"),
    ;

    val filter: MediaFilter get() = if (this == Animated) MediaFilter.ANIMATED else MediaFilter.ANY

    fun admits(post: Post): Boolean = when (this) {
        Any -> true
        Animated -> isAnimatedPost(post)
        Stills -> !isAnimatedPost(post)
    }

    companion object {
        fun of(animatedOnly: Boolean, stillsOnly: Boolean): ForYouMedia = when {
            stillsOnly -> Stills
            animatedOnly -> Animated
            else -> Any
        }
    }
}

data class ForYouLane(
    val source: SourceKey,
    val tags: List<String>,
    val cursor: FeedCursor,
    val codexId: String? = null,
    val codexName: String? = null,
) {
    val id: String get() = "${codexId?.let { "codex:$it:" }.orEmpty()}${source.id}:${tags.sorted().joinToString("+")}"

    val label: String get() = codexName ?: tags.joinToString(" + ") { it.replace('_', ' ') }
}

interface ForYouRouteEngine {
    fun availableSources(settings: AppSettings): List<SourceKey>

    suspend fun lanes(request: ForYouFeedRequest): List<ForYouLane>

    suspend fun loadPage(continuation: FeedCursor, sources: Set<SourceKey>): UnifiedSearchResult
    suspend fun resolvePost(postId: PostId): Post?

    val codexSeeds: StateFlow<CodexLaneSeed?> get() = NO_CODEX_SEEDS

    fun takeCodexSeed(profileId: String): CodexLaneSeed? = null

    fun readsMoods(source: SourceKey): Boolean = false

    suspend fun mood(request: ForYouFeedRequest, sentence: String, without: Set<String>): MoodLookup = MoodLookup.Unreachable

    suspend fun lastDeck(request: ForYouFeedRequest): List<Post> = emptyList()

    suspend fun rememberDeck(request: ForYouFeedRequest, posts: List<Post>) = Unit
}

internal fun ForYouFeedRequest.blocked() = settings.hiddenSeeds(settings.hideRules())

internal fun AppSettings.hiddenSeeds(rules: HideRules): List<ForYouBlacklistEntry> =
    forYouBlacklistByProfile[activeProfileId].orEmpty() +
        rules.artistTags.flatMap { (source, tags) -> tags.map { ForYouBlacklistEntry(source, listOf(it)) } }

internal fun ForYouFeedRequest.deckKey(): String =
    listOf(settings.activeProfileId, selectedSources.map { it.id }.sorted().joinToString(","), sortMode.name, media.key).joinToString("|")

private val NO_CODEX_SEEDS = MutableStateFlow<CodexLaneSeed?>(null)
