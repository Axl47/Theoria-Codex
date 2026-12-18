package com.theoriacodex.data.android.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomUpgradeJourneyTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TheoriaRoomDatabase::class.java)

    @Test fun `oldest saved library survives the entire registered upgrade and two reopens (ADR 0012)`() = runTest {
        RoomUpgradeScenario.verify(ApplicationProvider.getApplicationContext<Context>(), helper, 25)
    }

    @Test fun `a library older than schema 25 is refused and left intact (ADR 0012)`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "schema-24.db"
        context.deleteDatabase(name)
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use {
            it.execSQL("CREATE TABLE codices (codex_id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL)")
            it.execSQL("INSERT INTO codices VALUES ('saved', 'Saved')")
            it.version = 24
        }
        val database = TheoriaRoomDatabase.create(context, name)
        val failure = runCatching { openProfileLibrary(database) }.exceptionOrNull()
        database.close()
        assertTrue(failure.toString(), failure is IllegalStateException)
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use {
            assertEquals(24, it.version)
            it.rawQuery("SELECT name FROM codices", null).use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("Saved", rows.getString(0))
            }
        }
        context.deleteDatabase(name)
    }

    @Test fun `a library from a newer schema is refused and left intact (ADR 0012)`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "schema-newer.db"
        val current = createdVersion(context)
        context.deleteDatabase(name)
        helper.createDatabase(name, current).use {
            it.execSQL("INSERT INTO codices(codex_id,name,created_at_epoch_ms,display_order) VALUES('saved','Saved',1,0)")
            it.version = current + 1
        }
        val database = TheoriaRoomDatabase.create(context, name)
        val failure = runCatching { openProfileLibrary(database) }.exceptionOrNull()
        database.close()
        assertTrue(failure.toString(), failure is IllegalStateException)
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use {
            assertEquals(current + 1, it.version)
            it.rawQuery("SELECT name FROM codices", null).use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("Saved", rows.getString(0))
            }
        }
        context.deleteDatabase(name)
    }

    @Test fun `a series stored before shelves keeps everything, prefers no group, has no page layout and sits on no shelf (ADR 0252)`() = RoomMigrationScenarios.groupsAndLayoutsArriveEmpty(helper)

    @Test fun `a series entry stored before seasons keeps everything and lists no season (ADR 0256)`() = RoomMigrationScenarios.seasonsArriveEmpty(helper)

    @Test fun `a Codex stored before Smart Codices keeps everything and has no rule`() = RoomMigrationScenarios.smartRulesArriveEmpty(helper)

    @Test fun `a library from before description search keeps its pictures and has no descriptions, which follow their post`() =
        RoomMigrationScenarios.descriptionVectorsArriveEmpty(helper)

    @Test fun `a series stored before attempt times keeps everything and has no failed check on record (ADR 0287)`() =
        RoomMigrationScenarios.attemptTimesArriveEmpty(helper)

    @Test fun `registered migrations step one version at a time from 25 to the version a new library is created at, each with a scenario (ADR 0012)`() {
        val created = createdVersion(ApplicationProvider.getApplicationContext<Context>())
        val steps = TheoriaRoomDatabase.MIGRATIONS.map { it.startVersion to it.endVersion }

        assertEquals((25 until created).map { it to it + 1 }, steps)
        assertEquals(steps.map { it.first }.toSet(), RoomMigrationScenarios.steps.keys)
    }

    private fun createdVersion(context: Context): Int {
        val name = "created-version.db"
        context.deleteDatabase(name)
        val database = TheoriaRoomDatabase.create(context, name)
        return try {
            database.openHelper.writableDatabase.version
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }
}
