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
}
