package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.LibraryScope
import com.theoriacodex.data.repository.ProfileLibraryIds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ActiveLibraryScopeTest {
    @Test fun `the Library is the active profile's own Codices and likes, never another profile's or a virtual Codex (ADR 0243)`() = runTest {
        val codices = InMemoryCodexRepository()
        val own = ProfileLibraryIds.codex(DEFAULT_MAIN_PROFILE_ID, "mine")
        val likes = ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID)
        listOf(own, likes, "legacy", ProfileLibraryIds.codex("other", "theirs"), "${ProfileLibraryIds.VIRTUAL_CODEX_PREFIX}recent")
            .forEachIndexed { index, id -> codices.ensureCodex(id, "Codex $index") }

        val scope = activeLibraryScope(InMemorySettingsRepository(), codices)

        assertEquals(LibraryScope(DEFAULT_MAIN_PROFILE_ID, setOf(own, likes, "legacy")), scope)
    }
}
