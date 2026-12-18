package com.theoriacodex.app.media

import android.app.DownloadManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import androidx.core.net.toUri
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun hidePostDownloadNotices(context: Context, io: CoroutineContext = Dispatchers.IO) {
    withContext(io) {
        val asking = runCatchingPreservingCancellation { downloadsAskingForACompletionNotice(context.contentResolver) }
            .onFailure(::reportUnhidden)
            .getOrDefault(emptyList())
        asking.forEach { hidePostDownloadNotice(context, it) }
        if (asking.isNotEmpty()) redrawDownloadNotices(context)
    }
}

internal fun hidePostDownloadNotice(context: Context, downloadId: Long) {
    val hidden = ContentValues().apply {
        put(VISIBILITY, DownloadManager.Request.VISIBILITY_VISIBLE)
        put("title", PRIVATE_DOWNLOAD_TITLE)
        put("description", DOWNLOAD_DESCRIPTION)
    }
    runCatching { context.contentResolver.update(ContentUris.withAppendedId(OWN_DOWNLOADS, downloadId), hidden, null, null) }
        .onFailure(::reportUnhidden)
}

private fun redrawDownloadNotices(context: Context) {
    runCatching { context.contentResolver.delete(ContentUris.withAppendedId(OWN_DOWNLOADS, NO_SUCH_DOWNLOAD), null, null) }
        .onFailure(::reportUnhidden)
}

private fun downloadsAskingForACompletionNotice(resolver: ContentResolver): List<Long> =
    resolver.query(OWN_DOWNLOADS, arrayOf("_id", VISIBILITY), null, null, null)?.use { rows ->
        buildList {
            while (rows.moveToNext()) {
                if (rows.getInt(1) == DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED) add(rows.getLong(0))
            }
        }
    }.orEmpty()

private fun reportUnhidden(cause: Throwable) = Diagnostics.report("downloads", "A download notice could not be hidden", cause)

private const val VISIBILITY = "visibility"
private const val NO_SUCH_DOWNLOAD = Long.MAX_VALUE
private val OWN_DOWNLOADS = "content://downloads/my_downloads".toUri()
