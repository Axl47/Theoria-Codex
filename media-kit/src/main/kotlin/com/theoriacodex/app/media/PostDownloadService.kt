package com.theoriacodex.app.media

import android.app.DownloadManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Environment
import androidx.core.net.toUri
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object PostDownloadService {
    internal fun enqueuePostDownloadId(
        context: Context,
        post: Post,
        selected: SelectedDownloadMedia?,
        settings: com.theoriacodex.data.repository.CacheSettings,
        marker: String? = null,
    ): Long? {
        val candidate = if (selected == null) postDownloadMediaCandidate(post) ?: return null else null
        val media = (selected?.media ?: requireNotNull(candidate).ref)
            .withVideoQuality(settings.downloadQuality, context.isMediaNetworkMetered())
        val url = if (candidate != null) {
            media.url ?: candidate.url
        } else {
            media.url?.takeIf(String::isNotBlank) ?: return null
        }
        return enqueueDownload(
            context = context,
            url = url,
            mime = media.mime,
            headers = candidate?.requestHeaders ?: post.id.source.requestHeaders(),
            fileName = buildDownloadFileName(
                post = post,
                media = media,
                fallbackUrl = url,
                pageIndex = selected?.pageIndex,
                totalPages = selected?.totalPages ?: 1,
            ),
            description = post.pageUrl ?: DOWNLOAD_DESCRIPTION,
            settings = settings,
            marker = marker,
        )
    }

    fun buildDownloadFileName(
        post: Post,
        media: ImageRef,
        fallbackUrl: String,
        pageIndex: Int?,
        totalPages: Int,
    ): String {
        val extension = fileExtension(fallbackUrl, media.mime)
        val title = post.title?.sanitizeFileName()?.takeUtf8Bytes(100)?.takeIf(String::isNotBlank)
        val encodedId = URLEncoder.encode(post.id.sourcePostId, Charsets.UTF_8.name())
        val id = encodedId.takeIf { it.length <= 96 } ?: MessageDigest.getInstance("SHA-256")
            .digest(post.id.sourcePostId.toByteArray()).toHexString(endIndex = 16)
        val identity = "${post.id.source.id.lowercase()}_$id"
        val base = title?.let { "${it}_$identity" } ?: identity
        val pageSuffix = if (pageIndex != null && totalPages > 1) "_p${pageIndex + 1}" else ""
        return if (extension.isNotBlank()) {
            "${base}$pageSuffix.$extension"
        } else {
            "$base$pageSuffix"
        }
    }

    private fun enqueueDownload(
        context: Context,
        url: String,
        mime: String?,
        headers: Map<String, String>,
        fileName: String,
        description: String,
        settings: com.theoriacodex.data.repository.CacheSettings,
        marker: String? = null,
    ): Long? {
        val tracked = if (marker == null) url.toUri() else url.toUri().buildUpon().fragment(downloadRequestMarker(marker)).build()
        val request = DownloadManager.Request(tracked)
            .setAllowedOverMetered(settings.downloadsOverMetered)
            .setAllowedOverRoaming(settings.downloadsOverRoaming)
        if (!mime.isNullOrBlank()) {
            request.setMimeType(mime)
        }
        headers.forEach { (name, value) ->
            request.addRequestHeader(name, value)
        }
        runCatching {
            request.setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "$DOWNLOAD_DIRECTORY/$fileName",
            )
        }.onFailure {
            request.setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_DOWNLOADS,
                fileName,
            )
        }

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return null
        val locked = appLockOn(context)
        request.setTitle(if (locked) PRIVATE_DOWNLOAD_TITLE else fileName)
        request.setDescription(if (locked) DOWNLOAD_DESCRIPTION else description)
        request.setNotificationVisibility(
            if (locked) {
                DownloadManager.Request.VISIBILITY_VISIBLE
            } else {
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            },
        )
        return runCatching {
            manager.enqueue(request)
        }.getOrNull()?.also { if (!locked && appLockOn(context)) hidePostDownloadNotice(context, it) }
    }
}

private const val DOWNLOAD_DIRECTORY = "TheoriaCodex"
private const val DOWNLOAD_DESCRIPTION = "Saved from Theoria Codex"
private const val PRIVATE_DOWNLOAD_TITLE = "Download"

private fun fileExtension(location: String, mime: String?): String {
    val pathExtension = location
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('/', "")
        .substringAfterLast('.', "")
        .takeIf { extension -> extension.matches(Regex("[A-Za-z0-9]{1,8}")) }
    if (!pathExtension.isNullOrBlank()) {
        return normalizeExtension(pathExtension)
    }
    return when (mime?.substringBefore(';')?.trim()?.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        else -> ""
    }
}

private fun normalizeExtension(extension: String): String {
    return when (val normalized = extension.trim().lowercase()) {
        "jpeg" -> "jpg"
        else -> normalized
    }
}

private fun String.sanitizeFileName(): String {
    return trim().replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|\\s]+"), "_").trim('_', '.')
}

private fun String.takeUtf8Bytes(limit: Int): String = buildString {
    var bytes = 0
    var offset = 0
    while (offset < this@takeUtf8Bytes.length) {
        val point = this@takeUtf8Bytes.codePointAt(offset)
        val text = String(Character.toChars(point))
        bytes += text.toByteArray(Charsets.UTF_8).size
        if (bytes > limit) break
        append(text)
        offset += Character.charCount(point)
    }
}

fun downloadRequestMarker(marker: String): String = "theoria-download:$marker"

suspend fun hidePostDownloadNotices(context: Context, io: CoroutineContext = Dispatchers.IO) {
    withContext(io) {
        val ids = runCatchingPreservingCancellation { downloadsAskingForACompletionNotice(context.contentResolver) }
            .onFailure(::reportUnhidden)
            .getOrDefault(emptyList())
        hideNotices(context, ids)
    }
}

internal fun hidePostDownloadNotice(context: Context, downloadId: Long) = hideNotices(context, listOf(downloadId))

private fun hideNotices(context: Context, downloadIds: List<Long>) {
    val retitled = downloadIds.filter { rewriteDownload(context, it, genericTitle()) }
    if (retitled.isEmpty()) return
    redrawDownloadNotices(context)
    if (retitled.count { rewriteDownload(context, it, progressOnly()) } > 0) redrawDownloadNotices(context)
}

private fun genericTitle() = ContentValues().apply {
    put("title", PRIVATE_DOWNLOAD_TITLE)
    put("description", DOWNLOAD_DESCRIPTION)
}

private fun progressOnly() = ContentValues().apply { put(VISIBILITY, DownloadManager.Request.VISIBILITY_VISIBLE) }

private fun rewriteDownload(context: Context, downloadId: Long, values: ContentValues): Boolean =
    runCatching { context.contentResolver.update(ContentUris.withAppendedId(OWN_DOWNLOADS, downloadId), values, null, null) > 0 }
        .onFailure(::reportUnhidden)
        .getOrDefault(false)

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
private val OWN_DOWNLOADS by lazy { "content://downloads/my_downloads".toUri() }
