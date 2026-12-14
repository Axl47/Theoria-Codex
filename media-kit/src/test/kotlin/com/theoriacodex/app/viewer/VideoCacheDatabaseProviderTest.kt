@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VideoCacheDatabaseProviderTest {
    @Test
    fun `video cache database opens in WAL mode with NORMAL synchronous commits (ADR 0267)`() {
        val context = RuntimeEnvironment.getApplication()
        val legacy = StandaloneDatabaseProvider(context)
        try {
            val legacyDb = legacy.writableDatabase
            legacyDb.rawQuery("PRAGMA journal_mode = DELETE", null).use { cursor ->
                cursor.moveToFirst()
                assertEquals("delete", cursor.getString(0).lowercase())
            }
            legacyDb.execSQL("CREATE TABLE IF NOT EXISTS legacy_probe (id INTEGER PRIMARY KEY)")
            legacyDb.execSQL("INSERT OR REPLACE INTO legacy_probe (id) VALUES (7)")
        } finally {
            legacy.close()
        }

        val provider = VideoCacheDatabaseProvider(context)
        try {
            val db = provider.writableDatabase
            val journalMode = db.rawQuery("PRAGMA journal_mode", null).use { cursor ->
                cursor.moveToFirst()
                cursor.getString(0).lowercase()
            }
            val synchronous = db.rawQuery("PRAGMA synchronous", null).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
            val preserved = db.rawQuery("SELECT id FROM legacy_probe", null).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
            assertEquals("wal", journalMode)
            assertEquals(1, synchronous)
            assertEquals(7, preserved)
        } finally {
            provider.close()
        }
    }
}
