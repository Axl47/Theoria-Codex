package com.theoriacodex.app.media

import android.app.Application
import android.app.DownloadManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PostDownloadNoticesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    class Downloads : ContentProvider() {
        val visibilities = linkedMapOf<Long, Int>()
        val updates = mutableMapOf<Long, ContentValues>()
        var refused: Long? = null
        val deletedAfter = mutableListOf<Pair<Long, Set<Long>>>()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf("_id", "visibility")).apply { visibilities.forEach { (id, visibility) -> addRow(arrayOf<Any>(id, visibility)) } }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            val id = ContentUris.parseId(uri)
            require(id != refused) { "refused" }
            updates[id] = ContentValues(values)
            return 1
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            deletedAfter += ContentUris.parseId(uri) to updates.keys.toSet()
            return 0
        }
    }

    @Test fun `every download still asking for a completion notice loses it and its title, and one refusal stops no other (ADR 0187)`() = runBlocking {
        val provider = Robolectric.buildContentProvider(Downloads::class.java).create("downloads").get()
        provider.visibilities[1] = DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        provider.visibilities[2] = DownloadManager.Request.VISIBILITY_VISIBLE
        provider.visibilities[3] = DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        provider.visibilities[4] = DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        provider.refused = 3

        hidePostDownloadNotices(context)

        assertEquals(setOf(1L, 4L), provider.updates.keys)
        assertEquals(listOf(Long.MAX_VALUE to setOf(1L, 4L)), provider.deletedAfter)
        provider.updates.values.forEach {
            assertEquals(DownloadManager.Request.VISIBILITY_VISIBLE, it.getAsInteger("visibility"))
            assertEquals("Download", it.getAsString("title"))
            assertEquals("Saved from Theoria Codex", it.getAsString("description"))
        }
    }

    @Test fun `copied text is marked sensitive only while App Lock is on (ADR 0187)`() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        fun sensitive(): Boolean {
            copyTextToClipboard(context, "tags", "one, two")
            return clipboard.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        }

        assertEquals(false, sensitive())
        appLockPreferences(context).edit { putBoolean(APP_LOCK_ENABLED_KEY, true) }
        assertEquals(true, sensitive())
    }
}
