package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

fun List<FollowedCreator>.absorbing(absorbed: Map<PostId, Post>): List<FollowedCreator> {
    val unread = flatMapTo(HashSet()) { follow -> follow.newPostIds.map(PostId::markKey) }
    val dropped = absorbed.filterKeys { it.markKey() in unread }
    if (dropped.isEmpty()) return this
    val seen = flatMapTo(HashSet()) { follow -> follow.seenPostIds.map { PostId(follow.creator.source, it).markKey() } }
    val unannounced = flatMapTo(HashSet()) { follow -> follow.unannouncedPostIds.map { PostId(follow.creator.source, it).markKey() } }
    val adopted = LinkedHashMap<PostId, Pair<Post, Boolean>>()
    dropped.forEach { (id, card) ->
        val key = card.id.markKey()
        if (key in unread || key in seen) return@forEach
        val announced = adopted[card.id]?.second ?: false
        adopted[card.id] = card to (announced || id.markKey() in unannounced)
    }
    return map { follow ->
        val source = follow.creator.source
        val own = dropped.keys.filter { it.source == source }.mapTo(HashSet()) { it.sourcePostId }
        val owned = adopted.values.filter { (card, _) ->
            card.id.source == source && card.creatorProfiles.any { it.followKey() == follow.creator.followKey() }
        }
        if (own.isEmpty() && owned.isEmpty()) follow
        else follow.withMarks(owned.fold(follow.marks.absorbing(own)) { marks, (card, pending) -> marks.adopting(card.id.sourcePostId, pending) })
    }
}

fun Map<String, NewPostMarks>.absorbing(absorbed: Map<PostId, Post>): Map<String, NewPostMarks> =
    mapValues { (_, marks) ->
        val unread = marks.newPostIds.toHashSet()
        val dropped = absorbed.filterKeys { it.markKey() in unread }
        if (dropped.isEmpty()) return@mapValues marks
        val seen = marks.seenPostIds.toHashSet()
        val pending = marks.unannouncedPostIds.toHashSet()
        dropped.entries.fold(marks.absorbing(dropped.keys.mapTo(HashSet(), PostId::markKey))) { next, (id, card) ->
            val key = card.id.markKey()
            if (key in unread || key in seen) next else next.adopting(key, id.markKey() in pending)
        }
    }
