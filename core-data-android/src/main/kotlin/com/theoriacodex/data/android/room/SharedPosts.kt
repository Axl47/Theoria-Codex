package com.theoriacodex.data.android.room

import com.theoriacodex.data.repository.CodexLikesPolicy
import com.theoriacodex.data.repository.mergeSparsePost
import com.theoriacodex.data.storage.PostStorageCodec
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.tags.tasteTags
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

internal class SharedPosts(database: TheoriaRoomDatabase) {
    private val dao = database.codexLikesDao()
    private val journal = PostChangeJournal.of(database)
    private val keptForUndo = keptForUndo(database)

    fun upsert(post: Post) {
        merge(post) { stored -> mergeSparsePost(stored, post) }
    }

    fun restore(snapshot: Post): Boolean = merge(snapshot) { stored -> mergeSparsePost(snapshot, stored) }

    fun insertIfMissing(post: Post): Boolean {
        journal.record(post.id.source.id, post.id.sourcePostId)
        val inserted = dao.insertPost(PostEntity(post.id.source.id, post.id.sourcePostId, LocalPostPayloadCodec.encode(post))) != -1L
        if (inserted) teachLikes(post)
        return inserted
    }

    fun insertLike(like: LikedPostEntity) {
        dao.insertLike(like)
        dao.post(like.source, like.sourcePostId)?.let { teachLikes(LocalPostPayloadCodec.decode(it)) }
    }

    fun keepForUndo(postIds: List<Pair<String, String>>) {
        keptForUndo.addAll(postIds)
    }

    fun releaseIfOrphaned(postIds: List<Pair<String, String>>) {
        postIds.distinct().filterNot(keptForUndo::contains).forEach { (source, sourcePostId) ->
            journal.record(source, sourcePostId)
            dao.deleteOrphanPost(source, sourcePostId)
        }
    }

    private fun merge(post: Post, combine: (Post) -> Post): Boolean {
        val source = post.id.source.id
        val sourcePostId = post.id.sourcePostId
        val existingEntity = dao.post(source, sourcePostId)
        if (existingEntity == null && insertIfMissing(post)) return true

        val current = requireNotNull(existingEntity ?: dao.post(source, sourcePostId)) {
            "Shared Post disappeared while merging $source:$sourcePostId"
        }
        val existing = LocalPostPayloadCodec.decode(current)
        val merged = PostStorageCodec.encode(combine(existing))
        val stored = PostStorageCodec.decode(merged)
        if (stored != existing) {
            journal.record(source, sourcePostId)
            check(dao.updatePostPayload(source, sourcePostId, LocalPostPayloadCodec.encode(merged)) == 1) {
                "Shared Post disappeared while updating $source:$sourcePostId"
            }
            stored?.let(::teachLikes)
        }
        return false
    }

    private fun teachLikes(post: Post) {
        val tags = tasteTags(post)
        if (tags.isEmpty()) return
        dao.likesOfPost(post.id.source.id, post.id.sourcePostId).forEach { like ->
            val kept = LikedTagsCodec.decode(like.tagsJson)
            val learned = CodexLikesPolicy.normalizeLikedTags(kept + tags)
            if (learned != kept) dao.updateLikeTags(like.profileId, like.source, like.sourcePostId, LikedTagsCodec.encode(learned))
        }
    }

    private companion object {
        private val kept = WeakHashMap<TheoriaRoomDatabase, MutableSet<Pair<String, String>>>()

        fun keptForUndo(database: TheoriaRoomDatabase): MutableSet<Pair<String, String>> =
            synchronized(kept) { kept.getOrPut(database) { ConcurrentHashMap.newKeySet() } }
    }
}
