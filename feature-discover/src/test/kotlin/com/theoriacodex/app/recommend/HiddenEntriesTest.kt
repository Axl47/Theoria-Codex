package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenEntriesTest {
    @Test fun `linked accounts are one entry that unhides every one of them and hides them again (ADR 0089)`() = runTest {
        val pixiv = CreatorProfile(SourceKey.PIXIV, "Mika", "7", uploadsQuery = "7")
        val iwara = CreatorProfile(SourceKey.IWARA, "mika3d", "m", uploadsQuery = "m")
        val settings = InMemorySettingsRepository()
        settings.updateSettings { it.copy(creatorAliases = listOf(listOf(pixiv, iwara))) }
        val profile = settings.observeSettings().first().activeProfileId
        settings.addForYouBlacklistEntry(profile, SourceKey.PIXIV, listOf("cat"))
        settings.hideCreators(profile, listOf(iwara, pixiv))
        suspend fun entries() = settings.observeSettings().first().hiddenEntries()
        val listed = listOf("Mika" to "Creator · Pixiv · Iwara", "cat" to "Pixiv")
        assertEquals(listed, entries().map { it.label to it.detail })

        val mika = entries().first()
        mika.unhide(settings, profile)
        assertEquals(listed.drop(1), entries().map { it.label to it.detail })
        mika.hideAgain(settings, profile)
        assertEquals(listed, entries().map { it.label to it.detail })
    }
}
