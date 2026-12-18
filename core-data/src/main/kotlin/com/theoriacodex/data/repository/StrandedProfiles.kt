package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.Codex

suspend fun SettingsRepository.reclaimStrandedProfiles(codices: List<Codex>, likedProfileIds: Iterable<String>) {
    val owners = codices.map { ProfileLibraryIds.ownerOf(it.codexId) } + likedProfileIds
    val codexNames = codices.associate { it.codexId to it.name }
    fun recordedName(profileId: String) =
        codexNames[ProfileLibraryIds.likes(profileId)]?.let(ProfileLibraryIds::profileNameFromLikes)
    val defaults = defaultRecommendationProfiles().toSet()
    updateSettings { current ->
        val renamed = current.recommendationProfiles.map { profile ->
            val recorded = recordedName(profile.profileId).takeIf { profile in defaults }
            if (recorded == null) profile else profile.copy(name = recorded)
        }
        val known = renamed.mapTo(hashSetOf()) { it.profileId }
        val stranded = owners.filter(String::isNotBlank).distinct().filterNot(known::contains).sorted()
        val recorded = stranded.mapNotNull(::recordedName)
        current.copy(recommendationProfiles = stranded.fold(renamed) { profiles, profileId ->
            val name = recordedName(profileId) ?: recoveredName(profiles.map { it.name } + recorded)
            profiles + RecommendationProfile(profileId, name)
        })
    }
}

private fun recoveredName(taken: List<String>): String = generateSequence(1) { it + 1 }
    .map { if (it == 1) "Recovered profile" else "Recovered profile $it" }
    .first { it !in taken }
