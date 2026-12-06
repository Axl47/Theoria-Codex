package com.theoriacodex.data.repository

import com.theoriacodex.domain.vision.LibraryScope

object ProfileLibraryIds {
    const val CODEX_PREFIX = "profile_codex"
    const val LIKES_PREFIX = "system_likes_codex"
    const val VIRTUAL_CODEX_PREFIX = "system:"

    fun likes(profileId: String): String =
        if (profileId == DEFAULT_MAIN_PROFILE_ID) LIKES_PREFIX else "${LIKES_PREFIX}_$profileId"

    fun codex(profileId: String, uniqueId: String): String = "${CODEX_PREFIX}_${profileId}_$uniqueId"

    fun libraryScope(profileId: String, codexIds: Iterable<String>): LibraryScope = LibraryScope(
        profileId,
        codexIds.filterTo(mutableSetOf(likes(profileId))) { !it.startsWith(VIRTUAL_CODEX_PREFIX) && belongsTo(it, profileId) },
    )

    fun belongsTo(codexId: String, profileId: String): Boolean = when {
        codexId.startsWith(LIKES_PREFIX) -> codexId == likes(profileId)
        codexId.startsWith("${CODEX_PREFIX}_") -> prefixedOwner(codexId) == profileId
        else -> profileId == DEFAULT_MAIN_PROFILE_ID
    }

    fun statisticsOwner(codexId: String, activeProfileId: String): String =
        if (codexId.startsWith(VIRTUAL_CODEX_PREFIX)) activeProfileId else ownerOf(codexId)

    fun ownerOf(codexId: String): String = prefixedOwner(codexId) ?: DEFAULT_MAIN_PROFILE_ID

    fun ownerOf(codexId: String, knownProfileIds: Set<String>): String? {
        if (codexId.startsWith(VIRTUAL_CODEX_PREFIX)) {
            return DEFAULT_MAIN_PROFILE_ID.takeIf { it in knownProfileIds }
        }
        return ownerOf(codexId).takeIf { it in knownProfileIds }
    }

    private fun prefixedOwner(codexId: String): String? = when {
        codexId.startsWith("${LIKES_PREFIX}_") -> codexId.removePrefix("${LIKES_PREFIX}_")
        codexId.startsWith("${CODEX_PREFIX}_") ->
            codexId.removePrefix("${CODEX_PREFIX}_").takeIf { '_' in it }?.substringBeforeLast('_')
        else -> null
    }?.takeIf(String::isNotBlank)
}
