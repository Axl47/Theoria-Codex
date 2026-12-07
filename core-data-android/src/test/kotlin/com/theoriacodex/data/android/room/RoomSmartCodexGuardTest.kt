package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.domain.model.SmartCodexRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSmartCodexGuardTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private val content = RoomCodexLikesRepository(database, clock = { 10L })

    @After fun tearDown() = database.close()

    @Test fun `empty-Codex cleanup never deletes a Smart Codex, which holds no items by design (ADR 0257)`() = runTest {
        val smart = content.createSmartCodex("profile-main", "Cats", SmartCodexRule(tags = listOf("cat")))
        assertFalse(content.deleteCodexIfEmpty(smart.codexId))
        assertTrue(content.observeCodices().first().any { it.codexId == smart.codexId })
    }
}
