package com.theoriacodex.app.media

import android.app.Application
import android.app.DownloadManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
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
        val updates = mutableMapOf<String, ContentValues>()
        override fun onCreate() = true
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            updates[uri.toString()] = ContentValues(values)
            return 1
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    }

    @Test fun `switching App Lock on takes the completion notice from every download already handed over (ADR 0187)`() = runBlocking {
        val provider = Robolectric.buildContentProvider(Downloads::class.java).create("downloads").get()
        val manager = context.getSystemService(DownloadManager::class.java)
        val ids = listOf("a", "b").map { manager.enqueue(DownloadManager.Request("https://example.test/$it".toUri()).setTitle("$it.jpg")) }

        hidePostDownloadNotices(context)

        assertEquals(ids.map { "content://downloads/my_downloads/$it" }.toSet(), provider.updates.keys)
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
