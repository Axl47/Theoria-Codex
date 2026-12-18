package com.theoriacodex.data.android.room

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class TheoriaRoomSchemaTest(private val from: Int) {
    @get:Rule
    val migrationHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TheoriaRoomDatabase::class.java)

    @Test
    fun migrationKeepsAndChangesExactlyItsSeededRows() = RoomMigrationScenarios.steps.getValue(from)(migrationHelper)

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "from {0}")
        fun steps(): List<Int> = RoomMigrationScenarios.steps.keys.sorted()
    }
}
