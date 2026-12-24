package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.first

class InMemoryCodexLikesTransactions(
    val codices: CodexRepository = InMemoryCodexRepository(),
    val likes: InMemoryLikesRepository = InMemoryLikesRepository(),
) : CodexLikesTransactions {
    override suspend fun cleanCodex(request: CodexCleaningRequest): CodexCleaningSnapshot {
        (request.comparisonIds + request.targetId).forEach { check(codices.observeCodex(it).first() != null) }
        val compared = request.comparisonIds.flatMap { codices.observeCodexItems(it).first() }.map { it.postId }.toSet()
        val items = codices.observeCodexItems(request.targetId).first().filter { it.postId in compared }
        val posts = items.map { checkNotNull(codices.getPost(it.postId)) }
        val removedLikes = if (request.targetId == ProfileLibraryIds.likes(request.profileId)) {
            val ids = items.map { it.postId }.toSet()
            likes.observeLikes(request.profileId).first().filter { it.postId in ids }
        } else emptyList()
        codices.removeItems(request.targetId, items.map { it.postId }.toSet())
        likes.removeLikes(request.profileId, removedLikes.map { it.postId }.toSet())
        return CodexCleaningSnapshot(request, items, posts, removedLikes)
    }

    override suspend fun restoreCleanedCodex(snapshot: CodexCleaningSnapshot) {
        check(codices.observeCodex(snapshot.request.targetId).first() != null)
        codices.restoreItems(snapshot.items, snapshot.posts)
        likes.restoreLikes(snapshot.likes)
    }

    override suspend fun removeProfileLibrary(profileId: String) {
        codices.observeCodices().first().filter { ProfileLibraryIds.belongsTo(it.codexId, profileId) }
            .forEach { codices.deleteCodex(it.codexId) }
        likes.clearLikes(profileId)
    }

    override suspend fun importCodex(
        codexId: String,
        name: String,
        posts: List<Post>,
    ): CodexBulkImportResult {
        check(!ProfileLibraryIds.isSmartCodex(codexId)) { "A Smart Codex holds no items" }
        val codex = codices.ensureCodex(codexId, name)
        val uniquePosts = posts.distinctBy(Post::id)
        val newPosts = uniquePosts.filter { codices.getPost(it.id) == null }.mapTo(mutableSetOf(), Post::id)
        uniquePosts.forEach { post -> codices.addItem(codex.codexId, post) }
        return CodexBulkImportResult(
            codex = codex,
            acceptedPosts = uniquePosts.size,
            newPosts = newPosts,
        )
    }

    override suspend fun reorderCodices(codexIdsInOrder: List<String>) {
        val current = codices.observeCodices().first()
        val resolved = CodexLikesPolicy.resolveCompleteCodexOrder(current, codexIdsInOrder) ?: return
        val store = checkNotNull(codices as? InMemoryCodexRepository) { "Reordering needs an InMemoryCodexRepository" }
        resolved.forEachIndexed { index, codex -> store.reorderCodex(codex.codexId, index) }
    }

    override suspend fun toggleLikeAndSyncSystemCodex(
        profileId: String,
        systemCodexId: String,
        systemCodexName: String,
        post: Post,
        tags: List<String>,
        eligibleAutomaticCodexIds: Set<String>,
    ): Boolean {
        if (CodexLikesPolicy.normalizeProfileId(profileId).isBlank()) return false
        val codex = codices.observeCodex(systemCodexId).first() ?: codices.ensureCodex(systemCodexId, systemCodexName)
        val nowLiked = likes.toggleLike(profileId, post.id, tags)
        if (nowLiked) {
            codices.addItem(codex.codexId, post)
            eligibleAutomaticCodexIds.forEach { automaticCodexId ->
                val automaticCodex = codices.observeCodex(automaticCodexId).first()
                if (
                    automaticCodex != null &&
                    CodexLikesPolicy.postMatchesAutomaticTagGroups(post, automaticCodex.automaticTags)
                ) {
                    codices.addItem(automaticCodexId, post)
                }
            }
        } else {
            codices.removeItems(codex.codexId, setOf(post.id))
        }
        return nowLiked
    }

    override suspend fun clearLikesAndLikedMemberships(
        profileId: String,
        systemCodexId: String,
    ): ClearedLikesSnapshot? {
        val likedIds = likes.observeLikedPostIds(profileId).first()
        val removedLikes = likes.observeLikes(profileId).first()
        val memberships = codices.observeCodexItems(systemCodexId).first().filter { it.postId in likedIds }
        val posts = codices.observeCodexPosts(systemCodexId, CodexSortMode.NEWEST_SAVED).first().filter { it.id in likedIds }
        likes.clearLikes(profileId)
        likedIds.forEach { postId ->
            codices.removeItems(systemCodexId, setOf(postId))
        }
        return ClearedLikesSnapshot(memberships, posts, removedLikes).takeIf { removedLikes.isNotEmpty() }
    }

    override suspend fun restoreClearedLikes(snapshot: ClearedLikesSnapshot) {
        codices.restoreItems(snapshot.items, snapshot.posts)
        likes.restoreLikes(snapshot.likes)
    }
}
