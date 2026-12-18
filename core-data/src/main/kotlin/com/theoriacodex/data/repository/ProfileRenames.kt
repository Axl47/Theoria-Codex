package com.theoriacodex.data.repository

import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

suspend fun SettingsRepository.renameProfileAndLikes(codices: CodexRepository, profileId: String, name: String): Boolean =
    withContext(NonCancellable) {
        val id = CodexLikesPolicy.normalizeProfileId(profileId)
        val trimmed = name.trim()
        if (trimmed.isEmpty() || observeSettings().first().recommendationProfiles.none { it.profileId == id }) {
            return@withContext false
        }
        val likesId = ProfileLibraryIds.likes(id)
        val previous = codices.observeCodex(likesId).first()?.name?.takeIf { it != ProfileLibraryIds.likesName(trimmed) }
        if (previous != null) codices.renameCodex(likesId, ProfileLibraryIds.likesName(trimmed))
        val renamed = runCatchingExceptionsPreservingCancellation { renameRecommendationProfile(id, trimmed) }
        if (renamed.getOrNull() != true && previous != null) {
            runCatchingExceptionsPreservingCancellation { codices.renameCodex(likesId, previous) }
                .onFailure { undo -> renamed.exceptionOrNull()?.addSuppressed(undo) ?: throw undo }
        }
        renamed.getOrThrow()
    }
