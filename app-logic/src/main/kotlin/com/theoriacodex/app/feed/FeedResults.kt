package com.theoriacodex.app.feed

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.FileGroups
import com.theoriacodex.domain.model.plusFiles
import com.theoriacodex.domain.orchestration.SourceRunStatus

fun mergeFeedPosts(existing: List<Post>, folded: List<Post>, incoming: List<Post>): FileGroups {
    val fresh = incoming.associateBy(Post::id)
    return existing.map { post -> fresh[post.id] ?: post }.plusFiles(folded.map { post -> fresh[post.id] ?: post }, incoming)
}

fun mergeFeedStatuses(previous: List<SourceRunStatus>, incoming: List<SourceRunStatus>): List<SourceRunStatus> =
    (previous.associateBy(SourceRunStatus::source) + incoming.associateBy(SourceRunStatus::source))
        .values.sortedBy { it.source.id }
