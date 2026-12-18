package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.Codex

suspend fun SettingsRepository.reclaimStrandedProfiles(codices: List<Codex>, likedProfileIds: Iterable<String>) {
    val owners = codices.map { ProfileLibraryIds.ownerOf(it.codexId) } + likedProfileIds
    val codexNames = codices.associate { it.codexId to it.name }
    updateSettings { current ->
        val known = current.recommendationProfiles.mapTo(hashSetOf()) { it.profileId }
        val stranded = owners.filter(String::isNotBlank).distinct().filterNot(known::contains).sorted()
        current.copy(recommendationProfiles = stranded.fold(current.recommendationProfiles) { profiles, profileId ->
            val name = codexNames[ProfileLibraryIds.likes(profileId)]?.let(ProfileLibraryIds::profileNameFromLikes)
                ?: recoveredName(profiles.map { it.name })
            profiles + RecommendationProfile(profileId, name)
        })
    }
}

private fun recoveredName(taken: List<String>): String = generateSequence(1) { it + 1 }
    .map { if (it == 1) "Recovered profile" else "Recovered profile $it" }
    .first { it !in taken }
