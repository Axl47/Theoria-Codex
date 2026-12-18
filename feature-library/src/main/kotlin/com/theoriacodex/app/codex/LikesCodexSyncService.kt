package com.theoriacodex.app.codex

import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.data.repository.ClearedLikesSnapshot
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexLikesTransactions
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.LikesRepository
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.hasItsDefaultName
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LikesCodexSyncService constructor(
    private val transactions: CodexLikesTransactions,
    private val codexRepository: CodexRepository,
    private val likes: LikesRepository,
    private val mirrors: FileMirrorIndex = FileMirrorIndex(),
    private val canonicalizePost: (Post) -> Post = { it },
) {
    private val writes = Mutex()

    suspend fun toggle(
        profile: RecommendationProfile,
        post: Post,
        trainingTags: List<String>,
    ): LikeToggleOutcome = writes.withLock {
        val likedCopies = likedCopies(profile, post)
        if (likedCopies.isEmpty()) return@withLock toggleOne(profile, post, trainingTags)
        likedCopies.forEach { id ->
            val copy = if (id == post.id) post else codexRepository.getPost(id) ?: return@forEach
            toggleOne(profile, copy, trainingTags)
        }
        LikeToggleOutcome.UNLIKED
    }

    suspend fun likeIfAbsent(profile: RecommendationProfile, post: Post, trainingTags: List<String>): LikedPost? = writes.withLock {
        if (likedCopies(profile, post).isNotEmpty()) return@withLock null
        check(toggleOne(profile, post, trainingTags) == LikeToggleOutcome.LIKED) { "The Like was not added" }
        storedLike(profile.profileId, post)
    }

    suspend fun removeLike(profile: RecommendationProfile, post: Post, like: LikedPost) = writes.withLock {
        if (storedLike(profile.profileId, post)?.likedAtEpochMs == like.likedAtEpochMs) toggleOne(profile, post, like.tags)
    }

    private suspend fun likedCopies(profile: RecommendationProfile, post: Post): Set<PostId> =
        mirrors.copiesOf(post).intersect(likes.observeLikedPostIds(profile.profileId).first())

    private suspend fun storedLike(profileId: String, post: Post): LikedPost? =
        likes.observeLikes(profileId).first().firstOrNull { like -> like.postId == post.id }

    private suspend fun toggleOne(
        profile: RecommendationProfile,
        post: Post,
        trainingTags: List<String>,
    ): LikeToggleOutcome {
        val systemCodexId = likesCodexIdForProfile(profile.profileId)
        val automaticCodexIds = codexRepository.observeCodices().first()
            .asSequence()
            .filter { codex ->
                codex.codexId != systemCodexId &&
                    codexTakesSaves(codex.codexId, profile.profileId)
            }
            .mapTo(linkedSetOf()) { codex -> codex.codexId }
        val nowLiked = transactions.toggleLikeAndSyncSystemCodex(
            profileId = profile.profileId,
            systemCodexId = systemCodexId,
            systemCodexName = ProfileLibraryIds.likesName(profile.name),
            post = canonicalizePost(post),
            tags = trainingTags,
            eligibleAutomaticCodexIds = automaticCodexIds,
        ).nowLiked
        return if (nowLiked) LikeToggleOutcome.LIKED else LikeToggleOutcome.UNLIKED
    }

    suspend fun clearProfile(profileId: String): ClearedLikesSnapshot? =
        transactions.clearLikesAndLikedMemberships(
            profileId = profileId,
            systemCodexId = likesCodexIdForProfile(profileId),
        ).undo

    suspend fun restoreClearedLikes(snapshot: ClearedLikesSnapshot) = transactions.restoreClearedLikes(snapshot)

    suspend fun ensureProfileCodex(profile: RecommendationProfile): String {
        val codexId = likesCodexIdForProfile(profile.profileId)
        val recorded = codexRepository.observeCodex(codexId).first()?.name?.let(ProfileLibraryIds::profileNameFromLikes)
        if (profile.hasItsDefaultName() && recorded != null) return codexId
        return codexRepository.ensureCodex(codexId, ProfileLibraryIds.likesName(profile.name)).codexId
    }
}

fun likesCodexIdForProfile(profileId: String): String {
    return ProfileLibraryIds.likes(profileId)
}

fun profileScopedCodexId(
    profileId: String,
    uniqueId: String = UUID.randomUUID().toString(),
): String = ProfileLibraryIds.codex(profileId, uniqueId)

internal const val LIKES_CODEX_ID_PREFIX = ProfileLibraryIds.LIKES_PREFIX
