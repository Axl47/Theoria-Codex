package com.theoriacodex.app.triage

import com.theoriacodex.app.codex.ChosenCodex
import com.theoriacodex.app.codex.SaveSuggestion
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.navigation.TriageSeed
import com.theoriacodex.domain.model.DateRange
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.PictureTags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

data class TriageFeedSnapshot(
    val posts: List<Post>,
    val canLoadMore: Boolean,
    val loaded: Int = posts.size,
    val loadingMore: Boolean = false,
    val pageFailed: Boolean = false,
)

interface TriageFeed {
    val snapshots: Flow<TriageFeedSnapshot>

    val ofCreator: Boolean get() = false

    fun loadNextPage()

    fun retryPage()

    companion object {
        fun fixed(posts: List<Post>): TriageFeed = object : TriageFeed {
            override val snapshots = flowOf(TriageFeedSnapshot(posts, canLoadMore = false))
            override fun loadNextPage() = Unit
            override fun retryPage() = Unit
        }
    }
}

fun FeedView.triageSeed(): TriageSeed = TriageSeed(visiblePosts, filters, durationFilterActive) { posts, dateRange, lengths ->
    (if (dateRange == filters.dateRange) postFilter else postFilter.withDateRange(dateRange)).filter(posts, lengths)
}

fun TriageSeed.settled(sameQuery: Boolean, dateRange: DateRange.Between?): TriageSeed =
    copy(posts = if (sameQuery) posts else emptyList(), filters = filters.copy(dateRange = dateRange))

typealias TriageReversal = suspend () -> Unit

interface TriageActions {
    val hidden: Flow<HideRules>

    suspend fun like(post: Post): TriageReversal?

    suspend fun hide(target: HideTarget): TriageReversal?

    fun atDecision(): TriageActions = this
}

fun interface TriageRemoval {
    suspend fun remove(post: Post): TriageReversal?
}

sealed interface TriageChoice {
    data object Like : TriageChoice
    data object Skip : TriageChoice

    data object Keep : TriageChoice
    data object Remove : TriageChoice
    data class Save(val codex: ChosenCodex) : TriageChoice
    data class Hide(val target: HideTarget) : TriageChoice
}

sealed interface TriageDecision {
    val post: Post

    data class Liked(override val post: Post) : TriageDecision
    data class Skipped(override val post: Post) : TriageDecision
    data class Kept(override val post: Post) : TriageDecision
    data class Removed(override val post: Post) : TriageDecision
    data class Saved(override val post: Post, val codexName: String) : TriageDecision
    data class Hid(override val post: Post, val target: HideTarget) : TriageDecision
}

data class TriageNotice(val decision: TriageDecision, val failed: Boolean)

data class TriageDeckState(
    val posts: List<Post> = emptyList(),
    val index: Int = 0,
    val canLoadMore: Boolean = false,
    val loaded: Boolean = false,
    val pageFailed: Boolean = false,
    val last: TriageDecision? = null,
    val notice: TriageNotice? = null,
    val passedOver: HideRules = HideRules(),
    val ownerHidden: HideRules = HideRules(),
    val pictures: PictureTags = PictureTags.None,
    val restored: PostId? = null,
    val removed: Set<PostId> = emptySet(),
    val elsewhere: Set<PostId> = emptySet(),
) {
    val current: Post? get() = posts.getOrNull(index)
    val next: Post? get() = posts.getOrNull(shownFrom(index + 1))

    fun upcoming(count: Int): List<Post> =
        generateSequence(shownFrom(index + 1)) { at -> shownFrom(at + 1) }.takeWhile { it < posts.size }.take(count).map(posts::get).toList()

    val finished: Boolean get() = loaded && index >= posts.size && !canLoadMore && !pageFailed

    val needsRetry: Boolean get() = loaded && index >= posts.size && pageFailed

    fun viewerLaunch(): Pair<List<Post>, Int> {
        val kept = posts.filterNot { it.id in removed }
        return kept to kept.indexOfFirst { it.id == current?.id }.coerceAtLeast(0)
    }

    fun shownFrom(from: Int): Int {
        var at = from
        while (at < posts.size && passesOver(posts[at])) at++
        return at
    }

    private fun passesOver(post: Post): Boolean {
        if (post.id == restored) return false
        return post.id in elsewhere || post.hiddenBy(passedOver, pictures) || post.hiddenBy(ownerHidden, pictures)
    }
}

internal fun choiceFor(
    direction: SwipeDirection,
    saveTarget: SaveSuggestion?,
    hide: HideTarget?,
    removes: Boolean = false,
): TriageChoice? = when (direction) {
    SwipeDirection.Right -> if (removes) TriageChoice.Keep else TriageChoice.Like
    SwipeDirection.Left -> if (removes) TriageChoice.Remove else TriageChoice.Skip
    SwipeDirection.Up -> saveTarget?.let { TriageChoice.Save(ChosenCodex.Existing(it.codexId, it.name)) }
    SwipeDirection.Down -> hide?.let(TriageChoice::Hide) ?: TriageChoice.Skip
}
