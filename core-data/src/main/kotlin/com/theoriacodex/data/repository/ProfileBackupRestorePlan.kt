package com.theoriacodex.data.repository

import java.security.MessageDigest

internal fun ProfileBackup.forLegacyRestore(operationId: String): ProfileBackup {
    val profileMap = settings.recommendationProfiles.mapIndexed { index, profile ->
        profile.profileId to "restored-$operationId-$index"
    }.toMap()
    val codexMap = library.codices.mapIndexed { index, codex ->
        val owner = profileMap.keys.single { ProfileLibraryIds.belongsTo(codex.codexId, it) }
        val restoredId = if (codex.codexId == ProfileLibraryIds.likes(owner)) {
            ProfileLibraryIds.likes(profileMap.getValue(owner))
        } else {
            ProfileLibraryIds.codex(profileMap.getValue(owner), "$operationId-$index")
        }
        codex.codexId to restoredId
    }.toMap()
    val primary = settings.recommendationProfiles.firstOrNull()?.profileId ?: DEFAULT_MAIN_PROFILE_ID
    val sourceStatistics = profileStatistics ?: statistics?.let { migrateLegacyStatistics(it, profileMap.keys, primary) }
    return copy(
        settings = settings.copy(
            followedCreators = settings.followedCreators.mapIndexed { index, follow ->
                follow.copy(membershipId = "restored-$operationId-$index")
            },
            recommendationProfiles = settings.recommendationProfiles.map {
                it.copy(profileId = profileMap.getValue(it.profileId), name = "${it.name} (restored)")
            },
            activeProfileId = profileMap.getValue(settings.activeProfileId),
            forYouBlacklistByProfile = settings.forYouBlacklistByProfile.mapKeys { profileMap.getValue(it.key) },
            favoriteTagsByProfile = settings.favoriteTagsByProfile.mapKeys { profileMap.getValue(it.key) },
        ),
        library = library.copy(
            codices = library.codices.map { it.copy(codexId = codexMap.getValue(it.codexId)) },
            items = library.items.map { it.copy(codexId = codexMap.getValue(it.codexId)) },
            likes = library.likes.map { it.copy(profileId = profileMap.getValue(it.profileId)) },
        ),
        savedSearches = savedSearches.mapIndexed { index, entry ->
            entry.copy(id = "restored-$operationId-$index")
        },
        statistics = null,
        profileStatistics = sourceStatistics?.entries?.associate { (oldProfileId, snapshot) ->
            val newProfileId = profileMap.getValue(oldProfileId)
            newProfileId to ProfileStatisticsSnapshot(
                lifetime = snapshot.lifetime.remapCodices(profileMap, codexMap),
                years = snapshot.years.mapValues { (year, yearly) ->
                    yearlyStatistics(newProfileId, year, yearly.statistics.remapCodices(profileMap, codexMap))
                },
            )
        },
    )
}

private fun LifetimeStatistics.remapCodices(
    profileMap: Map<String, String>,
    codexMap: Map<String, String>,
): LifetimeStatistics = copy(
    codexStatistics = codexStatistics.mapKeys { (id, _) -> remapCodexId(id, profileMap, codexMap) },
    codexEntryCounts = codexEntryCounts.mapKeys { (id, _) -> remapCodexId(id, profileMap, codexMap) },
)

private fun remapCodexId(
    codexId: String,
    profileMap: Map<String, String>,
    codexMap: Map<String, String>,
): String {
    codexMap[codexId]?.let { return it }
    if (codexId.startsWith(ProfileLibraryIds.VIRTUAL_CODEX_PREFIX)) return codexId
    val owner = ProfileLibraryIds.ownerOf(codexId)
    val newOwner = profileMap[owner] ?: return codexId
    return when {
        codexId == ProfileLibraryIds.likes(owner) -> ProfileLibraryIds.likes(newOwner)
        codexId.startsWith("${ProfileLibraryIds.CODEX_PREFIX}_") && '_' in codexId.removePrefix("${ProfileLibraryIds.CODEX_PREFIX}_") ->
            ProfileLibraryIds.codex(newOwner, codexId.substringAfterLast('_'))
        else -> ProfileLibraryIds.codex(
            newOwner,
            "legacy-" + MessageDigest.getInstance("SHA-256").digest(codexId.toByteArray(Charsets.UTF_8)).toHexString().take(16),
        )
    }
}

internal fun AppSettings.mergeRestoredSettings(imported: AppSettings, applyPreferences: Boolean): AppSettings {
    val existingProfileIds = recommendationProfiles.mapTo(mutableSetOf()) { it.profileId }
    val follows = (followedCreators + imported.followedCreators).distinctBy { it.creator.followKey() }
    require(follows.size <= MAX_FOLLOWED_CREATORS) { "Restore would exceed the followed-creator limit" }
    val preferences = if (applyPreferences) imported else this
    return copy(
        oldSearchBar = preferences.oldSearchBar,
        codexLibrarySort = preferences.codexLibrarySort,
        runtime = preferences.runtime,
        cache = preferences.cache,
        contentFilters = preferences.contentFilters,
        viewer = preferences.viewer,
        recommendationProfiles = recommendationProfiles + imported.recommendationProfiles.filterNot {
            it.profileId in existingProfileIds
        },
        favoriteTagsByProfile = favoriteTagsByProfile.unionByProfile(imported.favoriteTagsByProfile),
        forYouBlacklistByProfile = forYouBlacklistByProfile.unionByProfile(imported.forYouBlacklistByProfile),
        followedCreators = follows,
    ).requireSettingsCapacity()
}

private fun <T> Map<String, List<T>>.unionByProfile(imported: Map<String, List<T>>): Map<String, List<T>> =
    (keys + imported.keys).associateWith { profileId ->
        (this[profileId].orEmpty() + imported[profileId].orEmpty()).distinct()
    }
