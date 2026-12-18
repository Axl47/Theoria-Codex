package com.theoriacodex.app.media

import android.app.Application
import android.app.DownloadManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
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
import org.robolectric.Robolectric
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

    class Downloads : ContentProvider() {
        val visibilities = linkedMapOf<Long, Int>()
        var refused: Long? = null
        var refusesTitles = false
        val events = mutableListOf<String>()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf("_id", "visibility")).apply { visibilities.forEach { (id, visibility) -> addRow(arrayOf<Any>(id, visibility)) } }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            val id = ContentUris.parseId(uri)
            require(id != refused) { "refused" }
            require(!(refusesTitles && requireNotNull(values).containsKey("title"))) { "refused title" }
            val written = requireNotNull(values).keySet().sorted().joinToString { "$it=${values.get(it)}" }
            events += "$id: $written"
            return 1
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            events += "delete ${ContentUris.parseId(uri)}"
            return 0
        }
    }

    private fun downloads() = Robolectric.buildContentProvider(Downloads::class.java).create("downloads").get()

    @Test fun `every download still asking for a completion notice loses its title, is redrawn, then loses the notice, and one refusal stops no other (ADR 0187)`() = runBlocking {
        val provider = downloads()
        provider.visibilities[1] = DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        provider.visibilities[2] = DownloadManager.Request.VISIBILITY_VISIBLE
        provider.visibilities[3] = DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        provider.visibilities[4] = DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        provider.refused = 3

        hidePostDownloadNotices(context)

        assertEquals(
            listOf(
                "1: description=Saved from Theoria Codex, title=Download",
                "4: description=Saved from Theoria Codex, title=Download",
                "delete ${Long.MAX_VALUE}",
                "1: visibility=${DownloadManager.Request.VISIBILITY_VISIBLE}",
                "4: visibility=${DownloadManager.Request.VISIBILITY_VISIBLE}",
                "delete ${Long.MAX_VALUE}",
            ),
            provider.events,
        )
    }

    @Test fun `a download whose title cannot be rewritten still loses its completion notice (ADR 0187)`() = runBlocking {
        val provider = downloads()
        provider.visibilities[5] = DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        provider.refusesTitles = true

        hidePostDownloadNotices(context)

        assertEquals(listOf("5: visibility=${DownloadManager.Request.VISIBILITY_VISIBLE}", "delete ${Long.MAX_VALUE}"), provider.events)
    }

    @Test fun `a download handed over as the lock was switching on is rewritten and the notices redrawn (ADR 0187)`() = runBlocking {
        val provider = downloads()
        var reads = 0
        val switching = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                object : SharedPreferences by super.getSharedPreferences(name, mode) {
                    override fun getBoolean(key: String, defValue: Boolean) = reads++ > 0
                }
        }
        val backend = AndroidPostDownloadBackend(switching, { CacheSettings() }, { MediaLookupSources.None }, { it }, { _, _ -> Result.success(Unit) })
        val transfer = backend.prepare(PostDownloadRequest(testPost())) as PreparedPostDownload.Transfer

        val id = requireNotNull(transfer.enqueue())

        assertEquals(
            listOf(
                "$id: description=Saved from Theoria Codex, title=Download",
                "delete ${Long.MAX_VALUE}",
                "$id: visibility=${DownloadManager.Request.VISIBILITY_VISIBLE}",
                "delete ${Long.MAX_VALUE}",
            ),
            provider.events,
        )
    }

    @Test fun `a refused rewrite of a late hand-off redraws nothing (ADR 0187)`() {
        val provider = downloads()
        provider.refused = 9

        hidePostDownloadNotice(context, 9)

        assertEquals(emptyList<String>(), provider.events)
    }
}
