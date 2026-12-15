package com.theoriacodex.app.series

import android.app.Activity
import com.theoriacodex.app.checks.INBOX_URI
import com.theoriacodex.app.checks.InboxRequests
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.theoriacodex.app.MainActivity
import com.theoriacodex.app.R
import com.theoriacodex.app.checks.canPostOn
import com.theoriacodex.app.applock.postPrivately
import com.theoriacodex.data.repository.ChapterName
import com.theoriacodex.data.repository.DrainProgress
import com.theoriacodex.data.repository.QueuedChapter
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.title
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

internal const val NEW_CHAPTERS_CHANNEL = "new_chapters"
private const val NEW_CHAPTERS_GROUP = "new_chapters"

internal const val SERIES_NOTIFICATION_ID = 1
private const val SUMMARY_NOTIFICATION_ID = 2

internal suspend fun notifySeriesUpdate(context: Context, update: SeriesUpdate) {
    notifySeriesUpdates(context, listOf(update))
}

internal suspend fun notifySeriesUpdates(context: Context, updates: List<SeriesUpdate>): Set<SeriesId> {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (updates.isEmpty() || !manager.areNotificationsEnabled()) return emptySet()
    manager.createNotificationChannel(NotificationChannel(NEW_CHAPTERS_CHANNEL, "New chapters and episodes", NotificationManager.IMPORTANCE_DEFAULT))
    if (!manager.canPostOn(NEW_CHAPTERS_CHANNEL)) return emptySet()
    val credited = LinkedHashSet<SeriesId>()
    for ((index, update) in updates.withIndex()) {
        val tag = update.series.id.toString()
        val replacing = manager.activeNotifications.any { it.id == SERIES_NOTIFICATION_ID && it.tag == tag }
        if (!replacing && manager.activeNotifications.size >= ACTIVE_NOTIFICATION_GUARD) continue
        if (index > 0) delay(POST_SPACING_MS)
        postPrivately(context, tag, SERIES_NOTIFICATION_ID) { locked -> postSeriesUpdate(context, manager, update, locked) }
        credited += update.series.id
    }
    if (credited.isNotEmpty()) postPrivately(context, null, SUMMARY_NOTIFICATION_ID) { postSeriesSummary(context, manager, credited) }
    return credited
}

private fun postSeriesUpdate(context: Context, manager: NotificationManager, update: SeriesUpdate, locked: Boolean) {
    fun notification() = Notification.Builder(context, NEW_CHAPTERS_CHANNEL)
        .setSmallIcon(R.drawable.ic_notification_series)
        .setGroup(NEW_CHAPTERS_GROUP)
        .setAutoCancel(true)
    val tag = update.series.id.toString()
    fun opening(entry: String?) = PendingIntent.getActivity(
        context,
        0,
        Intent(Intent.ACTION_VIEW, seriesUri(update.series.id, entry), context, SeriesNotificationActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val builder = notification()
        .setContentTitle(if (locked) update.series.id.source.seriesKind.words.new(update.newEntries.size) else update.series.title)
        .setContentText(newEntriesText(update).takeUnless { locked })
        .setContentIntent(opening(entry = null))
    val replacing = manager.activeNotifications.any { it.id == SERIES_NOTIFICATION_ID && it.tag == tag }
    update.newEntries.singleOrNull()?.takeUnless { replacing }?.let { entry ->
        val action = update.series.id.source.seriesKind.words.open
        builder.addAction(Notification.Action.Builder(null, action, opening(entry.address)).build())
    }
    manager.notify(tag, SERIES_NOTIFICATION_ID, builder.build())
}

private fun postSeriesSummary(context: Context, manager: NotificationManager, posted: Set<SeriesId>) {
    val showing = manager.activeNotifications.filter { it.id == SERIES_NOTIFICATION_ID }.mapNotNullTo(HashSet()) { it.tag } + posted.map { it.toString() }
    if (showing.size <= 1) return
    val app = PendingIntent.getActivity(context, 0, Intent(context, SeriesNotificationActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    manager.notify(
        SUMMARY_NOTIFICATION_ID,
        Notification.Builder(context, NEW_CHAPTERS_CHANNEL).setSmallIcon(R.drawable.ic_notification_series)
            .setGroup(NEW_CHAPTERS_GROUP).setAutoCancel(true).setGroupSummary(true).setContentIntent(app).build(),
    )
}

internal const val MAX_SERIES_NOTIFICATIONS_PER_PASS = 20
private const val ACTIVE_NOTIFICATION_GUARD = 45
private const val POST_SPACING_MS = 250L

internal const val DOWNLOADS_CHANNEL = "chapter_downloads"

internal const val DOWNLOAD_PROGRESS_NOTIFICATION_ID = 3
internal const val DOWNLOADS_FAILED_NOTIFICATION_ID = 4

internal const val DOWNLOADS_WAITING_NOTIFICATION_ID = 5

internal fun downloadStartingNotification(context: Context): Notification =
    downloadProgressBuilder(context).setContentTitle(DOWNLOADING).setProgress(0, 0, true).build()

internal fun downloadProgressNotification(context: Context, progress: DrainProgress, locked: Boolean): Notification {
    val open = Intent(Intent.ACTION_VIEW, seriesUri(progress.seriesId), context, SeriesNotificationActivity::class.java)
    return downloadProgressBuilder(context)
        .setContentTitle(if (locked) DOWNLOADING else progress.series)
        .setContentText(downloadProgressText(progress, locked))
        .setProgress(PROGRESS_STEPS, progress.fraction?.let { (it * PROGRESS_STEPS).toInt().coerceIn(0, PROGRESS_STEPS) } ?: 0, progress.fraction == null)
        .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .build()
}

private fun downloadProgressBuilder(context: Context): Notification.Builder =
    downloadNotification(context).setOngoing(true).setOnlyAlertOnce(true)

private fun downloadProgressText(progress: DrainProgress, locked: Boolean): String =
    listOfNotNull(progress.chapter.takeUnless { locked }, "${progress.number} of ${progress.of}")
        .filter(String::isNotBlank).joinToString(" · ")

internal fun postDownloadProgress(context: Context, notification: Notification) {
    context.getSystemService(NotificationManager::class.java).notify(DOWNLOAD_PROGRESS_NOTIFICATION_ID, notification)
}

internal fun cancelDownloadProgress(context: Context) {
    context.getSystemService(NotificationManager::class.java).cancel(DOWNLOAD_PROGRESS_NOTIFICATION_ID)
}

internal fun notifyDownloadsFailed(context: Context, failed: List<ChapterName>, noSpace: Boolean, locked: Boolean) {
    postChaptersNotice(context, null, DOWNLOADS_FAILED_NOTIFICATION_ID, failedNotice(failed, locked, noSpace))
}

internal fun showDownloadsWaiting(context: Context, automatic: Boolean, waiting: Int, series: Series?, locked: Boolean) {
    if (waiting == 0) return clearDownloadsWaiting(context, automatic)
    postChaptersNotice(context, laneTag(automatic), DOWNLOADS_WAITING_NOTIFICATION_ID, waitingNotice(waiting, series, locked))
}

internal fun clearDownloadsWaiting(context: Context, automatic: Boolean) {
    context.getSystemService(NotificationManager::class.java).cancel(laneTag(automatic), DOWNLOADS_WAITING_NOTIFICATION_ID)
}

internal suspend fun followDownloadsWaiting(
    context: Context,
    waitingByLane: Flow<Map<Boolean, List<QueuedChapter>>>,
    series: suspend (SeriesId) -> Series?,
) {
    val shown = HashMap<Boolean, List<QueuedChapter>>()
    waitingByLane.collect { waiting ->
        for (automatic in listOf(false, true)) {
            val chapters = waiting[automatic].orEmpty()
            if (shown.put(automatic, chapters) == chapters) continue
            val shared = chapters.map { it.series }.distinct().singleOrNull()?.let { series(it) }
            postPrivately(context, laneTag(automatic), DOWNLOADS_WAITING_NOTIFICATION_ID) { locked ->
                showDownloadsWaiting(context, automatic, chapters.size, shared, locked)
            }
        }
    }
}

internal fun laneTag(automatic: Boolean) = if (automatic) "automatic" else "user"

internal data class ChaptersNotice(val title: String, val text: String?, val series: SeriesId?)

internal fun failedNotice(failed: List<ChapterName>, locked: Boolean, noSpace: Boolean = false): ChaptersNotice {
    val counted = if (failed.size == 1) "1 download failed" else "${failed.size} downloads failed"
    val reason = NOT_ENOUGH_STORAGE.takeIf { noSpace }
    val series = failed.sharedSeries()
    if (series == null || locked) return ChaptersNotice(counted, reason, series?.seriesId)
    val one = failed.singleOrNull()?.chapter?.takeIf(String::isNotBlank)
    val text = when {
        reason != null -> listOfNotNull(one ?: counted, reason).joinToString(" · ")
        one != null -> "$one could not be downloaded"
        else -> counted
    }
    return ChaptersNotice(series.series, text, series.seriesId)
}

private const val NOT_ENOUGH_STORAGE = "Not enough storage"

internal fun waitingNotice(waiting: Int, series: Series?, locked: Boolean): ChaptersNotice {
    val counted = if (waiting == 1) "1 download waiting" else "$waiting downloads waiting"
    if (series == null) return ChaptersNotice(counted, "Extensions unavailable", null)
    if (locked) return ChaptersNotice(counted, "Extension unavailable", series.id)
    return ChaptersNotice(series.title, "$counted · Extension unavailable", series.id)
}

private fun List<ChapterName>.sharedSeries(): ChapterName? =
    firstOrNull()?.takeIf { first -> first.series.isNotBlank() && all { it.seriesId == first.seriesId } }

private fun postChaptersNotice(context: Context, tag: String?, id: Int, notice: ChaptersNotice) {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    val open = Intent(context, SeriesNotificationActivity::class.java).apply {
        notice.series?.let { action = Intent.ACTION_VIEW; data = seriesUri(it) }
    }
    val intent = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val builder = downloadNotification(context).setContentTitle(notice.title).setContentIntent(intent).setAutoCancel(true)
    notice.text?.let(builder::setContentText)
    manager.notify(tag, id, builder.build())
}

private const val DOWNLOADING = "Downloading"
private const val PROGRESS_STEPS = 100

private fun downloadNotification(context: Context): Notification.Builder {
    context.getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(DOWNLOADS_CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
    return Notification.Builder(context, DOWNLOADS_CHANNEL).setSmallIcon(R.drawable.ic_notification_series)
}

class SeriesNotificationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.data?.let(::seriesLinkOfUri)
        if (intent.data == INBOX_URI) InboxRequests.requested.value = true
        if (link?.entry != null) getSystemService(NotificationManager::class.java).cancel(link.series.toString(), SERIES_NOTIFICATION_ID)
        opened.value = link
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    internal companion object {
        val opened = MutableStateFlow<SeriesLink?>(null)
    }
}

internal data class SeriesLink(val series: SeriesId, val entry: String? = null)

internal fun newEntriesText(update: SeriesUpdate): String =
    update.newEntries.singleOrNull()?.title ?: update.series.id.source.seriesKind.words.new(update.newEntries.size)

internal fun seriesUri(id: SeriesId, entry: String? = null): Uri = Uri.Builder().scheme(SERIES_URI_SCHEME).authority(SERIES_URI_HOST)
    .appendQueryParameter("source", id.source.id).appendQueryParameter("address", id.address)
    .apply { entry?.let { appendQueryParameter("entry", it) } }
    .build()

internal fun seriesLinkOfUri(uri: Uri): SeriesLink? {
    if (uri.scheme != SERIES_URI_SCHEME || uri.authority != SERIES_URI_HOST) return null
    val source = uri.getQueryParameter("source")?.let(SourceKey::parse) ?: return null
    return SeriesLink(SeriesId(source, uri.getQueryParameter("address") ?: return null), uri.getQueryParameter("entry"))
}

private const val SERIES_URI_SCHEME = "theoriacodex"
private const val SERIES_URI_HOST = "series"
