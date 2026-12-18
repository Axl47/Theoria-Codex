package com.theoriacodex.data.repository

import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRenamesTest {
    @Test fun `a rename that stops before settings are written finishes at the next start (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), "Likes")

        assertTrue(runCatching { settings.failingRename().renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, "Me") }.isFailure)
        settings.reclaimStrandedProfiles(codices.observeCodices().first(), emptyList())

        assertEquals("Me", settings.observeSettings().first().recommendationProfiles.first().name)
    }

    @Test fun `a rename back to the default name that stops halfway keeps the old name (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), "Likes")
        settings.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, "Me")

        assertTrue(runCatching { settings.failingRename().renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, "Main") }.isFailure)
        settings.reclaimStrandedProfiles(codices.observeCodices().first(), emptyList())

        assertEquals("Me", settings.observeSettings().first().recommendationProfiles.first().name)
    }

    @Test fun `renaming a profile renames its Likes Codex and creates none (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), "Likes")

        settings.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, " Me ")
        settings.renameProfileAndLikes(codices, "profile-alt", "Art")

        assertEquals(listOf("Me", "Art"), settings.observeSettings().first().recommendationProfiles.map { it.name })
        assertEquals("Likes (Me)", codices.observeCodex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID)).first()?.name)
        assertNull(codices.observeCodex(ProfileLibraryIds.likes("profile-alt")).first())
    }

    private fun SettingsRepository.failingRename(): SettingsRepository = object : SettingsRepository by this {
        override suspend fun renameRecommendationProfile(profileId: String, name: String): Boolean = throw IOException("disk full")
    }
}
