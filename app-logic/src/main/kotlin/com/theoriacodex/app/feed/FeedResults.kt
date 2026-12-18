package com.theoriacodex.app.feed

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.FileGroups
import com.theoriacodex.domain.model.groupedByFile
import com.theoriacodex.domain.orchestration.SourceRunStatus

fun mergeFeedPosts(existing: List<Post>, folded: List<Post>, incoming: List<Post>): FileGroups {
    val byId = LinkedHashMap((existing + folded).associateBy(Post::id))
    incoming.forEach { post -> byId[post.id] = post }
    return byId.values.groupedByFile()
}

fun mergeFeedStatuses(previous: List<SourceRunStatus>, incoming: List<SourceRunStatus>): List<SourceRunStatus> =
    (previous.associateBy(SourceRunStatus::source) + incoming.associateBy(SourceRunStatus::source))
        .values.sortedBy { it.source.id }
