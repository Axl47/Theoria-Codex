package com.theoriacodex.data.repository

suspend fun SettingsRepository.reclaimStrandedProfiles(codexIds: Iterable<String>, likedProfileIds: Iterable<String>) {
    val owners = codexIds.map(ProfileLibraryIds::ownerOf) + likedProfileIds
    updateSettings { current ->
        val known = current.recommendationProfiles.mapTo(hashSetOf()) { it.profileId }
        val stranded = owners.filter(String::isNotBlank).distinct().filterNot(known::contains).sorted()
        current.copy(recommendationProfiles = current.recommendationProfiles + stranded.mapIndexed { index, profileId ->
            RecommendationProfile(profileId, if (index == 0) "Recovered profile" else "Recovered profile ${index + 1}")
        })
    }
}
