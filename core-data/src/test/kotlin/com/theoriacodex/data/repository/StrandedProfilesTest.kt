package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.Codex
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class StrandedProfilesTest {
    @Test fun `recovered names never repeat and ignore a suffixed Likes name (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        settings.reclaimStrandedProfiles(emptyList(), listOf("first"))

        settings.reclaimStrandedProfiles(listOf(Codex(ProfileLibraryIds.likes("second"), "Likes (Art) 2", 0)), emptyList())

        assertEquals(
            listOf("Recovered profile", "Recovered profile 2"),
            settings.observeSettings().first().recommendationProfiles.takeLast(2).map { it.name },
        )
    }

    @Test fun `a generated name never repeats a recorded one, padded or later in order (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()

        settings.reclaimStrandedProfiles(
            listOf(Codex(ProfileLibraryIds.likes("b"), "Likes ( Recovered profile )", 0)), listOf("a"),
        )

        assertEquals(
            listOf("Recovered profile 2", "Recovered profile"),
            settings.observeSettings().first().recommendationProfiles.takeLast(2).map { it.name },
        )
    }

    @Test fun `a default profile under its default name takes the name its Likes Codex records (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()

        settings.reclaimStrandedProfiles(
            listOf(
                Codex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), "Likes (Me)", 0),
                Codex(ProfileLibraryIds.likes("profile-alt"), "Likes (Art)", 0),
            ),
            emptyList(),
        )

        assertEquals(listOf("Me", "Art"), settings.observeSettings().first().recommendationProfiles.map { it.name })
    }

    @Test fun `a name the settings hold is kept over a Likes Codex that disagrees (ADR 0324)`() = runTest {
        val settings = InMemorySettingsRepository()
        settings.renameRecommendationProfile("profile-alt", "Sketch")

        settings.reclaimStrandedProfiles(
            listOf(
                Codex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), "Likes", 0),
                Codex(ProfileLibraryIds.likes("profile-alt"), "Likes (Art)", 0),
            ),
            emptyList(),
        )

        assertEquals(listOf("Main", "Sketch"), settings.observeSettings().first().recommendationProfiles.map { it.name })
    }
}
