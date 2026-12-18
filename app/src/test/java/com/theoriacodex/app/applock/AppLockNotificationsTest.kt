package com.theoriacodex.app.applock

import android.app.Application
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.CLIP_OUTCOME_TAG
import com.theoriacodex.app.media.DownloadedPostFile
import com.theoriacodex.app.media.PostDownloadItem
import com.theoriacodex.app.media.PostDownloadRequest
import com.theoriacodex.app.media.notifyClipFailed
import com.theoriacodex.app.media.notifyClipSaved
import com.theoriacodex.app.series.ChaptersNotice
import com.theoriacodex.app.series.downloadProgressNotification
import com.theoriacodex.app.series.failedNotice
import com.theoriacodex.app.series.notifySeriesUpdate
import com.theoriacodex.app.series.waitingNotice
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.ChapterName
import com.theoriacodex.data.repository.DrainProgress
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppLockNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val series = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a"), "Private Series")

    private fun lock(enabled: Boolean) =
        context.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", enabled) }

    private fun Notification.shown() =
        extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() to extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun posted() = manager.activeNotifications.single().notification

    class Downloads : ContentProvider() {
        val hidden = mutableListOf<Long>()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf("_id", "visibility")).apply {
                addRow(arrayOf<Any>(7L, DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED))
            }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            if (values?.containsKey("visibility") == true) hidden += ContentUris.parseId(uri)
            return 1
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    }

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
    }

    @Test
    fun `a new-chapter notification names its series and chapter only while the app lock is off`() = runBlocking {
        val update = SeriesUpdate(series, listOf(SeriesEntry("/c/5", "Chapter 5")))

        lock(false)
        notifySeriesUpdate(context, update)
        assertEquals("Private Series" to "Chapter 5", posted().shown())

        lock(true)
        notifySeriesUpdate(context, update)
        assertEquals("1 new chapter" to null, posted().shown())
    }

    @Test
    fun `turning the app lock on clears titled notices already showing and leaves other channels`() = runBlocking {
        lock(false)
        notifySeriesUpdate(context, SeriesUpdate(series, listOf(SeriesEntry("/c/5", "Chapter 5"))))
        manager.createNotificationChannel(NotificationChannel("other", "Other", NotificationManager.IMPORTANCE_LOW))
        manager.notify(99, Notification.Builder(context, "other").setSmallIcon(android.R.drawable.ic_dialog_info).build())

        hidePrivateNotices(context)

        assertEquals(listOf(99), manager.activeNotifications.map { it.id })
    }

    @Test
    fun `a titled notice posted as the app lock turns on is cleared once it shows`() = runBlocking {
        val item = PostDownloadItem(7, PostDownloadRequest(testPost(title = "Private Post")))
        lock(false)

        postPrivately(context, CLIP_OUTCOME_TAG, item.id.toInt()) { locked ->
            lock(true)
            notifyClipSaved(context, item, DownloadedPostFile(Uri.parse("content://clips/7"), "video/mp4"), locked)
        }

        assertEquals(emptyList<Int>(), manager.activeNotifications.map { it.id })
    }

    @Test
    fun `cancelling right after a titled notice posts still clears it when the app lock turned on`() = runBlocking {
        val item = PostDownloadItem(8, PostDownloadRequest(testPost(title = "Private Post")))
        lock(false)

        runCatching {
            postPrivately(context, CLIP_OUTCOME_TAG, item.id.toInt()) { locked ->
                notifyClipSaved(context, item, DownloadedPostFile(Uri.parse("content://clips/8"), "video/mp4"), locked)
                lock(true)
                throw CancellationException("stopped")
            }
        }

        assertEquals(emptyList<Int>(), manager.activeNotifications.map { it.id })
    }

    @Test
    fun `download notices name their series and entry only while the app lock is off, in words that fit episodes too`() {
        val progress = DrainProgress("Private Series", "Episode 5", series.id, 1, 3, 0.4f)
        assertEquals("Private Series" to "Episode 5 · 1 of 3", downloadProgressNotification(context, progress, locked = false).shown())
        assertEquals("Downloading" to "1 of 3", downloadProgressNotification(context, progress, locked = true).shown())
        assertEquals(40, downloadProgressNotification(context, progress, locked = true).extras.getInt(Notification.EXTRA_PROGRESS))

        val failed = listOf(ChapterName(series.id, "Private Series", "Chapter 5"))
        assertEquals(ChaptersNotice("Private Series", "Chapter 5 could not be downloaded", series.id), failedNotice(failed, locked = false))
        assertEquals(ChaptersNotice("1 download failed", null, series.id), failedNotice(failed, locked = true))
        assertEquals(ChaptersNotice("Private Series", "Chapter 5 · Not enough storage", series.id), failedNotice(failed, locked = false, noSpace = true))
        assertEquals(ChaptersNotice("1 download failed", "Not enough storage", series.id), failedNotice(failed, locked = true, noSpace = true))
        assertEquals(ChaptersNotice("2 downloads waiting", "Extension unavailable", series.id), waitingNotice(2, series, locked = true))
    }

    @Test
    fun `clip notices name their post only while the app lock is off`() {
        val item = PostDownloadItem(7, PostDownloadRequest(testPost(title = "Private Post")))
        val file = DownloadedPostFile(Uri.parse("content://clips/7"), "video/mp4")

        notifyClipSaved(context, item, file, locked = false)
        assertEquals("Clip saved" to "Private Post", posted().shown())
        notifyClipSaved(context, item, file, locked = true)
        assertEquals("Clip saved" to null, posted().shown())

        notifyClipFailed(context, item, locked = false)
        assertEquals("Clip failed" to "Private Post", posted().shown())
        notifyClipFailed(context, item.copy(message = "Private Post could not be read"), locked = true)
        assertEquals("Clip failed" to null, posted().shown())
    }
}
