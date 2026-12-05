package com.theoriacodex.app.ui

import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.RecommendationProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class LibraryAccessViewModelTest {
    private val profiles = listOf(RecommendationProfile("main", "Main"), RecommendationProfile("second", "Second"))

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `Library search waits for stored settings, keeps its answer for a returning screen and closes when another profile becomes active (ADR 0244)`() {
        val stored = MutableStateFlow<AppSettings?>(null)
        val gate = LibraryAccessViewModel("second", stored.filterNotNull())
        assertNull(gate.access.value)
        stored.value = AppSettings(recommendationProfiles = profiles, activeProfileId = "second")
        assertEquals(true, gate.access.value?.open)
        stored.value = AppSettings(recommendationProfiles = profiles, activeProfileId = "main")
        assertEquals(false, gate.access.value?.open)
    }
}
