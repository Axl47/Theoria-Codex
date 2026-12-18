package com.theoriacodex.app.media

import android.app.DownloadManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import androidx.core.net.toUri
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun hidePostDownloadNotices(context: Context) {
    withContext(Dispatchers.IO) {
        runCatchingPreservingCancellation {
            val manager = context.getSystemService(DownloadManager::class.java)
            val hidden = ContentValues().apply {
                put("visibility", DownloadManager.Request.VISIBILITY_VISIBLE)
                put("title", PRIVATE_DOWNLOAD_TITLE)
                put("description", DOWNLOAD_DESCRIPTION)
            }
            manager.query(DownloadManager.Query()).use { rows ->
                val id = rows.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                while (rows.moveToNext()) {
                    context.contentResolver.update(ContentUris.withAppendedId(OWN_DOWNLOADS, rows.getLong(id)), hidden, null, null)
                }
            }
        }.onFailure { Diagnostics.report("downloads", "Download notices could not be hidden", it) }
    }
}

private val OWN_DOWNLOADS = "content://downloads/my_downloads".toUri()
