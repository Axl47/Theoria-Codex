package com.theoriacodex.app.ui.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import com.theoriacodex.app.recommend.TagAffinity
import com.theoriacodex.app.ui.components.TrailChipIcons
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken

sealed interface TrailFork {
    val key: String
    val label: String
    val icon: ImageVector?

    data class Creator(val creator: CreatorProfile) : TrailFork {
        override val key get() = "creator"
        override val label get() = creator.displayName
        override val icon get() = TrailChipIcons.Creator
    }

    data object Similar : TrailFork {
        override val key get() = "similar"
        override val label get() = "Similar"
        override val icon get() = TrailChipIcons.Similar
    }

    data class Tag(val tag: String, val source: SourceKey? = null) : TrailFork {
        override val key get() = source?.let { "tag:${it.id}:$tag" } ?: "tag:$tag"
        override val label get() = tag.replace('_', ' ')
        override val icon get() = null
    }
}

fun trailForks(
    post: Post,
    currentKey: String?,
    creator: CreatorProfile?,
    similarSupported: Boolean,
    affinities: List<TagAffinity>,
    covered: Collection<String>,
): List<TrailFork> {
    val searched = covered.mapTo(mutableSetOf(), ::normalizeMatchToken)
    val fresh = affinities.asSequence().filter { it.informative }.map { it.tag }.filter { normalizeMatchToken(it) !in searched }.distinctBy(::normalizeMatchToken).take(MAX_TAG_FORKS)
    val forks = listOfNotNull(creator?.let(TrailFork::Creator), TrailFork.Similar.takeIf { similarSupported }) + fresh.map(TrailFork::Tag)
    return forks.filterNot { it.request(post, levelQuery = null).trailKey() == currentKey }
}

fun TrailFork.request(post: Post, levelQuery: Query?): TrailRequest = when (this) {
    is TrailFork.Creator -> TrailRequest.Creator(creator, post)
    TrailFork.Similar -> TrailRequest.Similar(post)
    is TrailFork.Tag -> TrailRequest.Tag(tag, source ?: post.id.source, levelQuery, post)
}

private const val MAX_TAG_FORKS = 5
