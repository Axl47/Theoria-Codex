package com.theoriacodex.app.search

import androidx.compose.runtime.Composable
import com.theoriacodex.app.media.DurationFilterMetadata
import com.theoriacodex.app.ui.components.FeedPostFilter
import com.theoriacodex.app.ui.components.FeedTraceSections
import com.theoriacodex.app.ui.components.ListFrame
import com.theoriacodex.app.ui.components.RetainedFrames
import com.theoriacodex.app.ui.components.appendedAfterRemovals
import com.theoriacodex.app.ui.components.appendedTo
import com.theoriacodex.app.ui.components.rememberComputedOffMain
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

@Composable
fun rememberCarriedFilter(
    posts: List<Post>,
    durations: DurationFilterMetadata,
    filter: FeedPostFilter,
    retainKey: String,
): CarriedPosts {
    val known = durations.knownDurationMsByPostId
    val pass = { candidates: List<Post> -> filter.filter(candidates, known) }
    val durationsKey = if (posts === durations.presentedPosts) durations.presentedDurationsKey else known
    val carried = rememberComputedOffMain(
        posts, filter, durationsKey, section = FeedTraceSections.FILTER, retainKey = FilteredFrames.at(retainKey),
        extend = { previous: ListFrame<Post, FilteredPosts> -> extendFiltered(previous, posts, known, pass) }.takeIf { filter.incremental },
    ) { FilteredPosts(pass(posts), known, filter) }
    return CarriedPosts(carried.visible, carried.filter == filter)
}

class CarriedPosts(val visible: List<Post>, val current: Boolean)

internal class FilteredPosts(val visible: List<Post>, val durations: Map<PostId, Long>, val filter: FeedPostFilter? = null)

private val FilteredFrames = RetainedFrames<Post, FilteredPosts>()

internal fun extendFiltered(
    previous: ListFrame<Post, FilteredPosts>,
    posts: List<Post>,
    durations: Map<PostId, Long>,
    filter: (List<Post>) -> List<Post>,
): FilteredPosts? {
    val shown = previous.value.visible
    if (durations === previous.value.durations) {
        return posts.appendedTo(previous.list)?.let { FilteredPosts(shown + filter(it), durations, previous.value.filter) }
    }
    var nextShown = 0
    val appended = posts.appendedAfterRemovals(previous.list) { post, kept ->
        val wasShown = nextShown < shown.size && shown[nextShown] === post
        if (wasShown) nextShown++
        if (kept) durations[post.id] == previous.value.durations[post.id] else !wasShown
    } ?: return null
    return FilteredPosts(shown + filter(appended), durations, previous.value.filter)
}

