package com.theoriacodex.app.ui.navigation

import androidx.compose.runtime.staticCompositionLocalOf
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey

sealed interface TrailRequest {
    val from: Post

    data class Tag(val tag: String, val source: SourceKey, val context: Query?, override val from: Post) : TrailRequest

    data class Creator(val creator: CreatorProfile, override val from: Post) : TrailRequest

    data class Similar(override val from: Post) : TrailRequest

    data class LibrarySimilar(override val from: Post) : TrailRequest
}

fun TrailRequest.trailKey(): String = when (this) {
    is TrailRequest.Tag -> "tag:${source.id}:$tag"
    is TrailRequest.Creator -> "creator:${creator.source.id}:${creator.profileId ?: creator.displayName}"
    is TrailRequest.Similar -> "similar:${from.id.source.id}:${from.id.sourcePostId}"
    is TrailRequest.LibrarySimilar -> "similar-library:${from.id.source.id}:${from.id.sourcePostId}"
}

enum class TrailOutcome { Opened, Empty, Failed }

fun interface TrailOpener {
    suspend fun openTrail(request: TrailRequest): TrailOutcome

    companion object {
        val None = TrailOpener { TrailOutcome.Failed }
    }
}

val LocalTrailOpener = staticCompositionLocalOf { TrailOpener.None }
