package com.theoriacodex.data.repository

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRenamesTest {
    @Test fun `a rename that stops before settings are written finishes at the next start (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(MAIN_LIKES, "Likes")

        whileStoppedBeforeSettings(settings, codices, "Me") {
            settings.reclaimStrandedProfiles(codices.observeCodices().first(), emptyList())

            assertEquals("Me", settings.observeSettings().first().recommendationProfiles.first().name)
        }
    }

    @Test fun `a rename back to the default name that stops halfway keeps the old name (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(MAIN_LIKES, "Likes")
        settings.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, "Me")

        whileStoppedBeforeSettings(settings, codices, "Main") {
            settings.reclaimStrandedProfiles(codices.observeCodices().first(), emptyList())

            assertEquals("Me", settings.observeSettings().first().recommendationProfiles.first().name)
        }
    }

    @Test fun `a settings write that fails puts the Likes Codex name back (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(MAIN_LIKES, "Likes")
        val failing = object : SettingsRepository by settings {
            override suspend fun renameRecommendationProfile(profileId: String, name: String): Boolean = throw IOException("disk full")
        }

        assertTrue(runCatching { failing.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, "Me") }.isFailure)

        assertEquals("Likes", codices.observeCodex(MAIN_LIKES).first()?.name)
        assertEquals("Main", settings.observeSettings().first().recommendationProfiles.first().name)
    }

    @Test fun `a settings write that changes nothing puts the Likes Codex name back (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(MAIN_LIKES, "Likes")
        val refusing = object : SettingsRepository by settings {
            override suspend fun renameRecommendationProfile(profileId: String, name: String): Boolean = false
        }

        assertEquals(false, refusing.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, "Me"))

        assertEquals("Likes", codices.observeCodex(MAIN_LIKES).first()?.name)
    }

    @Test fun `leaving the screen mid-rename still writes the settings (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(MAIN_LIKES, "Likes")
        val settingsWrite = CompletableDeferred<Unit>()
        val slow = object : SettingsRepository by settings {
            override suspend fun renameRecommendationProfile(profileId: String, name: String): Boolean {
                settingsWrite.await()
                return settings.renameRecommendationProfile(profileId, name)
            }
        }
        val rename = launch { slow.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, "Me") }
        runCurrent()

        rename.cancel()
        settingsWrite.complete(Unit)
        rename.join()

        assertEquals("Me", settings.observeSettings().first().recommendationProfiles.first().name)
        assertEquals("Likes (Me)", codices.observeCodex(MAIN_LIKES).first()?.name)
    }

    @Test fun `renaming a profile renames its Likes Codex and creates none (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        val codices = InMemoryCodexRepository()
        codices.ensureCodex(MAIN_LIKES, "Likes")

        settings.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, " Me ")
        settings.renameProfileAndLikes(codices, "profile-alt", "Art")

        assertEquals(listOf("Me", "Art"), settings.observeSettings().first().recommendationProfiles.map { it.name })
        assertEquals("Likes (Me)", codices.observeCodex(MAIN_LIKES).first()?.name)
        assertNull(codices.observeCodex(ProfileLibraryIds.likes("profile-alt")).first())
    }

    private suspend fun TestScope.whileStoppedBeforeSettings(
        settings: SettingsRepository,
        codices: CodexRepository,
        name: String,
        check: suspend () -> Unit,
    ) {
        val settingsWrite = CompletableDeferred<Boolean>()
        val stalled = object : SettingsRepository by settings {
            override suspend fun renameRecommendationProfile(profileId: String, name: String): Boolean = settingsWrite.await()
        }
        val rename = launch { stalled.renameProfileAndLikes(codices, DEFAULT_MAIN_PROFILE_ID, name) }
        runCurrent()
        assertTrue(rename.isActive)
        assertEquals(ProfileLibraryIds.likesName(name), codices.observeCodex(MAIN_LIKES).first()?.name)
        check()
        settingsWrite.complete(false)
        rename.join()
    }
}

private val MAIN_LIKES = ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID)
