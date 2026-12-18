package com.theoriacodex.app.applock

import android.app.Application
import android.app.DownloadManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.appLockPreferences
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppLockDownloadNoticeTest {
    class Downloads : ContentProvider() {
        val hidden = mutableListOf<Long>()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf("_id", "visibility")).apply {
                addRow(arrayOf<Any>(7L, DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED))
            }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            hidden += ContentUris.parseId(uri)
            return 1
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `switching the lock on, and a later start with it on, hide the notices of earlier downloads (ADR 0187)`() {
        val provider = Robolectric.buildContentProvider(Downloads::class.java).create("downloads").get()
        val unlocked = AppLockViewModel(context, Dispatchers.Unconfined)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<Long>(), provider.hidden)

        unlocked.update(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(7L), provider.hidden)

        AppLockViewModel(context, Dispatchers.Unconfined)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(7L, 7L), provider.hidden)
        appLockPreferences(context).edit { clear() }
    }
}
