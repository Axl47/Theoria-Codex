package com.theoriacodex.app.media

import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.first

fun codexOfflineOwner(codexId: String): String = CODEX_OWNER_PREFIX + codexId

internal fun codexIdOfOfflineOwner(owner: String): String? =
    owner.takeIf { it.startsWith(CODEX_OWNER_PREFIX) }?.removePrefix(CODEX_OWNER_PREFIX)

suspend fun CodexRepository.stillWantedOffline(owner: String, ids: List<PostId>): Set<PostId> {
    val codexIds = if (owner == AUTOMATIC_OFFLINE_OWNER) observeCodices().first().mapTo(mutableSetOf(), Codex::codexId)
    else setOfNotNull(codexIdOfOfflineOwner(owner))
    return observeSavedPostIds(codexIds).first().intersect(ids.toSet())
}

suspend fun OfflineMediaCoordinator.removeProfile(profileId: String) {
    val owners = store.load().postsByOwner.keys + jobs.value.keys
    owners.filter { owner -> codexIdOfOfflineOwner(owner)?.let { ProfileLibraryIds.belongsTo(it, profileId) } == true }.forEach { remove(it) }
}

internal fun codexOfflineStates(
    owners: List<OfflineStorageOwner>,
    members: Map<String, Set<PostId>>,
    available: Set<PostId>,
): Map<String, CodexOfflineState> =
    owners.mapNotNull { owner ->
        val codexId = codexIdOfOfflineOwner(owner.id) ?: return@mapNotNull null
        val posts = members[codexId] ?: return@mapNotNull null
        val job = owner.job
        if (job?.isCancelled == true && owner.availablePosts == 0 && !owner.preparing) return@mapNotNull null
        val failedPosts = job?.failedPosts.orEmpty()
        val settled = posts.count { it in available || it in failedPosts }
        codexId to CodexOfflineState(
            fraction = if (posts.isEmpty()) 1f else settled.toFloat() / posts.size,
            running = owner.preparing || job?.isRunning == true,
            failed = job?.let { !it.isRunning && (it.failureReason != null || failedPosts.any(posts::contains)) } == true,
        )
    }.toMap()

private const val CODEX_OWNER_PREFIX = "codex:"
