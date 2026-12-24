package com.theoriacodex.app.acceptance

import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreAcceptanceTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the release data check accepts the settings, restore, statistics and site files written now (ADR 0200)`() = runBlocking {
        val current = folder.root.resolve("current")
        val shipped = folder.root.resolve("shipped")
        writeDataStores(current, shipped)
        verifyDataStores(current, shipped)
    }
}
