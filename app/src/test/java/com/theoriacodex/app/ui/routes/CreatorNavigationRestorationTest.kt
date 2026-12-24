package com.theoriacodex.app.ui.routes

import com.theoriacodex.app.creator.decodeCreatorNavigationIdentity
import com.theoriacodex.app.creator.encodeCreatorNavigationIdentity
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CreatorNavigationRestorationTest {
    @Test
    fun `creator navigation identity preserves native names and optional provider fields`() {
        val creator = CreatorProfile(SourceKey.HITOMI, "日本語", uploadsQuery = "artist:日本語")
        assertEquals(creator, decodeCreatorNavigationIdentity(encodeCreatorNavigationIdentity(creator)))
        assertNull(decodeCreatorNavigationIdentity(listOf("UNKNOWN", "Name", "1", "", "")))
        assertNull(decodeCreatorNavigationIdentity(emptyList()))
    }
}
