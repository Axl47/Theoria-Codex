package com.theoriacodex.app.media

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.IOException

internal class ExportProvider(private val root: File) : ContentProvider() {
    private val rows = linkedMapOf<Long, ContentValues>()
    var inserts = 0
    var failInsert = false
    var losePublishAcknowledgement = false
    var includedPending = false
    val rowCount get() = rows.size
    override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?): Cursor {
        val include = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING) == MediaStore.MATCH_INCLUDE
        includedPending = includedPending || include
        return rowsCursor(projection, queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS), include)
    }
    override fun onCreate() = true
    override fun getType(uri: Uri) = "video/mp4"
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        if (failInsert) throw IOException("MediaStore unavailable")
        val id = (++inserts).toLong()
        rows[id] = ContentValues(requireNotNull(values))
        return ContentUris.withAppendedId(uri, id)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        rowsCursor(projection, selectionArgs, false)
    private fun rowsCursor(projection: Array<out String>?, arguments: Array<out String>?, include: Boolean): Cursor =
        MatrixCursor(requireNotNull(projection)).apply {
            rows.filterValues { it.getAsString(MediaStore.Video.VideoColumns.DESCRIPTION) == arguments?.single() &&
                (include || it.getAsInteger(MediaStore.MediaColumns.IS_PENDING) != 1) }
                .keys.forEach { addRow(arrayOf(it)) }
        }
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        rows.getValue(ContentUris.parseId(uri)).putAll(requireNotNull(values))
        if (losePublishAcknowledgement) {
            losePublishAcknowledgement = false
            throw IOException("Published before caller acknowledgement")
        }
        return 1
    }
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        rows.remove(ContentUris.parseId(uri))
        file(uri).delete()
        return 1
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))
    fun file(uri: Uri) = root.resolve("${ContentUris.parseId(uri)}.mp4")
    fun clear() {
        rows.keys.forEach { root.resolve("$it.mp4").delete() }
        rows.clear()
    }
}
