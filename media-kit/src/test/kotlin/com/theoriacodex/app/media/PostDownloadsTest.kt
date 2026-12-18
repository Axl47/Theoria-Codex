package com.theoriacodex.app.media

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.MediaLookupSources
import com.theoriacodex.data.repository.CacheSettings
import com.theoriacodex.domain.model.ImageRef
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PostDownloadsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `a removal deletes the rows from the queue file it owns`() = runBlocking {
        val file = File(context.filesDir, "downloads/download_jobs.json")
        val store = FileBackedPostDownloadJobStore(file)
        store.save(listOf(PostDownloadBatch(1, "Saved", listOf(
            PostDownloadItem(2, PostDownloadRequest(testPost()), PostDownloadStatus.SAVED),
            PostDownloadItem(3, PostDownloadRequest(testPost()), PostDownloadStatus.SAVED),
        ))))
        val scope = CoroutineScope(SupervisorJob())
        try {
            val downloads = PostDownloads(context, file, scope, { CacheSettings() }, { MediaLookupSources.None }, { it }, { _, _ -> Result.success(Unit) }, sourcesReady = {})

            assertTrue(downloads.removeNow(setOf(2), deleteFiles = false))
            assertEquals(listOf(3L), store.load().flatMap { batch -> batch.items.map(PostDownloadItem::id) })
        } finally {
            scope.cancel()
        }
    }

    @Test fun `with app lock on, a download hides the title and page address and asks for no completion notice (ADR 0187)`() = runBlocking {
        val prefs = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE)
        val post = testPost(title = "Private Title").copy(pageUrl = "https://example.test/posts/private")
        val backend = AndroidPostDownloadBackend(context, { CacheSettings() }, { MediaLookupSources.None }, { it }, { _, _ -> Result.success(Unit) })
        val manager = context.getSystemService(DownloadManager::class.java)

        prefs.edit(commit = true) { putBoolean("enabled", false) }
        val openTransfer = backend.prepare(PostDownloadRequest(post)) as PreparedPostDownload.Transfer
        val openId = openTransfer.enqueue()
        assertNotNull(openId)
        val openRequest = shadowOf(shadowOf(manager).getRequest(requireNotNull(openId)))
        assertTrue(openRequest.title.toString().contains("Private_Title"))
        assertEquals("https://example.test/posts/private", openRequest.description.toString())
        assertEquals(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED, openRequest.notificationVisibility)

        prefs.edit(commit = true) { putBoolean("enabled", true) }
        val lockedTransfer = backend.prepare(PostDownloadRequest(post)) as PreparedPostDownload.Transfer
        val lockedId = lockedTransfer.enqueue()
        assertNotNull(lockedId)
        val lockedRequest = shadowOf(shadowOf(manager).getRequest(requireNotNull(lockedId)))
        assertEquals("Download", lockedRequest.title.toString())
        assertEquals("Saved from Theoria Codex", lockedRequest.description.toString())
        assertEquals(DownloadManager.Request.VISIBILITY_VISIBLE, lockedRequest.notificationVisibility)
    }

    @Test fun `saving a stand-in clip from the Viewer looks the post up and saves its real video (ADR 0320)`() = runBlocking {
        context.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", false) }
        val clip = ImageRef("https://example.test/preview.mp4", null, "video/mp4", isStandIn = true)
        val real = ImageRef("https://example.test/full.mp4", null, "video/mp4")
        val listing = testPost().copy(full = null, media = listOf(clip), isVideo = true)
        val backend = AndroidPostDownloadBackend(
            context, { CacheSettings() }, { MediaLookupSources.None }, { it.copy(full = real, media = listOf(real)) }, { _, _ -> Result.success(Unit) },
        )

        val transfer = backend.prepare(PostDownloadRequest(listing, SelectedDownloadMedia(clip, 0, 1))) as PreparedPostDownload.Transfer
        val request = shadowOf(shadowOf(context.getSystemService(DownloadManager::class.java)).getRequest(requireNotNull(transfer.enqueue())))

        assertEquals("https://example.test/full.mp4", request.uri.buildUpon().fragment(null).build().toString())
    }
}
