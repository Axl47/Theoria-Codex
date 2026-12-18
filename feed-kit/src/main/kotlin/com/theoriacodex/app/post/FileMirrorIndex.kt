package com.theoriacodex.app.post

import com.theoriacodex.domain.model.PictureHashIndex
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.fileHash
import com.theoriacodex.domain.model.isGallery
import com.theoriacodex.domain.model.pictureToMatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class FileMirrorIndex(private val maxListed: Int = MAX_LISTED_POSTS) {
    private val lock = Any()

    private val groupOf = HashMap<PostId, MutableSet<PostId>>()
    private val idsByFile = HashMap<String, MutableList<PostId>>()
    private val fileOf = HashMap<PostId, String>()
    private val pictureOf = HashMap<PostId, Long>()
    private val pictures = PictureHashIndex<PostId>()
    private val galleryOf = HashMap<PostId, Boolean>()
    private val storedPictures = HashMap<PostId, Long>()
    private val pinned = HashSet<PostId>()
    private val listed = LinkedHashSet<PostId>()
    private val mutableLinks = MutableStateFlow(0)

    val links: StateFlow<Int> = mutableLinks.asStateFlow()

    fun learn(posts: Iterable<Post>, stored: Boolean = false) {
        val learned = posts.map { LearnedPost(it.id, it.fileHash, it.pictureToMatch, it.isGallery) }
        learnAll { learned.fold(false) { changed, post -> learnPost(post, stored) or changed } }
    }

    fun learnPictures(hashes: Map<PostId, Long>) {
        learnAll {
            hashes.entries.fold(false) { changed, (id, hash) ->
                storedPictures[id] = hash
                (galleryOf[id] == false && learnOne(id, null, hash, stored = true)) or changed
            }
        }
    }

    private fun learnAll(learning: () -> Boolean) {
        var changed: Boolean
        synchronized(lock) {
            changed = learning()
            while (listed.size > maxListed) changed = forget(listed.first()) or changed
        }
        if (changed) mutableLinks.update { it + 1 }
    }

    private fun learnPost(post: LearnedPost, stored: Boolean): Boolean {
        galleryOf[post.id] = post.gallery
        if (post.gallery) pictureOf.remove(post.id)?.let { pictures.remove(post.id, it) }
        val picture = post.picture ?: storedPictures[post.id].takeUnless { post.gallery }
        return learnOne(post.id, post.file, picture, stored)
    }

    private fun learnOne(id: PostId, file: String?, picture: Long?, stored: Boolean): Boolean {
        var linked = false
        groupOf.getOrPut(id) { mutableSetOf(id) }
        listed.remove(id)
        if (stored) pinned += id else if (id !in pinned) listed += id
        if (file != null && fileOf.putIfAbsent(id, file) == null) {
            val sharing = idsByFile.getOrPut(file) { mutableListOf() }
            sharing.firstOrNull()?.let { other -> linked = link(id, other) }
            sharing += id
        }
        if (picture != null && pictureOf.putIfAbsent(id, picture) == null) {
            pictures.matches(picture).forEach { other -> linked = link(id, other) or linked }
            pictures.add(id, picture)
        }
        return linked
    }

    private fun forget(id: PostId): Boolean {
        listed.remove(id)
        galleryOf.remove(id)
        val group = groupOf.remove(id)?.apply { remove(id) }
        fileOf.remove(id)?.let { file ->
            val sharing = idsByFile.getValue(file)
            sharing.remove(id)
            if (sharing.isEmpty()) idsByFile.remove(file)
        }
        pictureOf.remove(id)?.let { picture -> pictures.remove(id, picture) }
        return !group.isNullOrEmpty()
    }

    private fun link(a: PostId, b: PostId): Boolean {
        val first = groupOf.getValue(a)
        val second = groupOf.getValue(b)
        if (first === second) return false
        val (into, from) = if (first.size >= second.size) first to second else second to first
        into += from
        from.forEach { groupOf[it] = into }
        return true
    }

    fun withCopies(ids: Set<PostId>): Set<PostId> = synchronized(lock) {
        val copies = ids.flatMapTo(HashSet()) { id -> groupOf[id]?.takeIf { it.size > 1 }.orEmpty() }
        if (copies.isEmpty()) ids else ids + copies
    }

    fun isCopy(post: Post, of: Post): Boolean = post.id == of.id || of.id in copiesOf(post) || post.id in copiesOf(of)

    fun copiesOf(post: Post): Set<PostId> = synchronized(lock) {
        val found = hashSetOf(post.id)
        groupOf[post.id]?.let(found::addAll)
        post.fileHash?.let(idsByFile::get)?.firstOrNull()?.let(groupOf::get)?.let(found::addAll)
        post.pictureToMatch?.let { hash -> pictures.matches(hash).forEach { id -> groupOf[id]?.let(found::addAll) } }
        found
    }

    private class LearnedPost(val id: PostId, val file: String?, val picture: Long?, val gallery: Boolean)

    private companion object {
        const val MAX_LISTED_POSTS = 4_000
    }
}
