package com.theoriacodex.app.media

import android.app.DownloadManager
import android.app.Instrumentation
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PostDownloadNoticeDeviceTest {
    @Test
    fun hidingNoticesTakesAFinishedDownloadsNameOffItsCompletionNotice_adr_0187() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "com.theoriacodex.debug")
        val manager = context.getSystemService(DownloadManager::class.java)
        val title = "notice-${UUID.randomUUID()}"
        val file = File(requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)), "$title.png")
        var id: Long? = null
        try {
            LoopbackDownload("notice bytes".toByteArray()).use { server ->
                id = manager.enqueue(
                    DownloadManager.Request(Uri.parse(server.url))
                        .setTitle(title)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationUri(Uri.fromFile(file)),
                )
                manager.awaitSuccess(requireNotNull(id))
            }
            val download = requireNotNull(id)
            instrumentation.awaitNotices("the completion notice to show") { it.completionNotice(download)?.contains(title) == true }
            SystemClock.sleep(2_000L)
            check(instrumentation.notices().completionNotice(download)?.contains(title) == true) { "The completion notice went away by itself" }
            runBlocking { hidePostDownloadNotices(context) }
            assertEquals(DownloadManager.Request.VISIBILITY_VISIBLE, context.downloadVisibility(download))
            instrumentation.awaitNotices("the completion notice to drop the file name") { it.completionNotice(download)?.contains(title) != true }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.BAKLAVA) {
                instrumentation.awaitNotices("the completion notice to leave the shade") { it.completionNotice(download) == null }
            }
        } finally {
            id?.let { manager.remove(it) }
            file.delete()
        }
    }

    private fun DownloadManager.awaitSuccess(id: Long) {
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val status = query(DownloadManager.Query().setFilterById(id)).use { rows ->
                check(rows.moveToFirst())
                rows.getInt(rows.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            }
            check(status != DownloadManager.STATUS_FAILED) { "Download $id failed" }
            if (status == DownloadManager.STATUS_SUCCESSFUL) return
            SystemClock.sleep(100L)
        }
        error("Download $id did not finish")
    }

    private fun Context.downloadVisibility(id: Long): Int =
        requireNotNull(contentResolver.query(Uri.parse("content://downloads/my_downloads/$id"), arrayOf("visibility"), null, null, null)).use { row ->
            check(row.moveToFirst())
            row.getInt(0)
        }

    private fun Instrumentation.awaitNotices(what: String, done: (String) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (done(notices())) return
            SystemClock.sleep(200L)
        }
        error("Timed out waiting for $what: " + notices().split("NotificationRecord(").filter { "providers.downloads" in it }.joinToString(" || ") { record ->
            record.lines().take(40).filter { line -> listOf("key=", "channel=", "flags=", "android.title", "android.text", "contentIntent", "groupKey", "pkg=").any { it in line } }
                .joinToString(" | ") { it.trim().take(160) }
        })
    }

    private fun String.completionNotice(download: Long): String? =
        split("NotificationRecord(").firstOrNull { "pkg=com.android.providers.downloads" in it && Regex("""tag=3:$download\b""").containsMatchIn(it) }

    private fun Instrumentation.notices(): String =
        ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand("dumpsys notification --noredact"))
            .bufferedReader().use { it.readText() }
}
