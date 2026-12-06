package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.media.isAnimatedPost
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchResult

data class ForYouFeedRequest(
    val settings: AppSettings,
    val availableSources: List<SourceKey>,
    val selectedSource: SourceKey?,
    val sortMode: SortMode,
    val media: ForYouMedia = ForYouMedia.Any,
    val snoozed: Set<ForYouLaneDialKey> = emptySet(),
    val codex: CodexLaneSeed? = null,
)

enum class ForYouMedia(internal val key: String) {
    Any("false"),
    Animated("true"),
    Stills("stills"),
    ;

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

    fun takeCodexSeed(profileId: String): CodexLaneSeed? = null

    suspend fun lastDeck(request: ForYouFeedRequest): List<Post> = emptyList()

    suspend fun rememberDeck(request: ForYouFeedRequest, posts: List<Post>) = Unit
}

internal fun ForYouFeedRequest.deckKey(): String =
    listOf(settings.activeProfileId, selectedSource?.id.orEmpty(), sortMode.name, media.key).joinToString("|")
