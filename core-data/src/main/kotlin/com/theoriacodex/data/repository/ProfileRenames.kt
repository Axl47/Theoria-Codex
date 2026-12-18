package com.theoriacodex.data.repository

import kotlinx.coroutines.flow.first

suspend fun SettingsRepository.renameProfileAndLikes(codices: CodexRepository, profileId: String, name: String): Boolean {
    val trimmed = name.trim()
    if (trimmed.isEmpty() || observeSettings().first().recommendationProfiles.none { it.profileId == profileId }) return false
    codices.renameCodex(ProfileLibraryIds.likes(profileId), ProfileLibraryIds.likesName(trimmed))
    return renameRecommendationProfile(profileId, trimmed)
}
