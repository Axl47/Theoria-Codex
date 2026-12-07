package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.ProfileLibraryIds

fun codexBelongsToProfile(codexId: String, profileId: String): Boolean = ProfileLibraryIds.belongsTo(codexId, profileId)

fun codexTakesSaves(codexId: String, profileId: String): Boolean =
    ProfileLibraryIds.holdsItems(codexId) && ProfileLibraryIds.belongsTo(codexId, profileId)
