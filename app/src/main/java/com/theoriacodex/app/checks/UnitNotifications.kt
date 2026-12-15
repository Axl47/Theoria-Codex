package com.theoriacodex.app.checks

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.theoriacodex.app.R
import com.theoriacodex.app.applock.postPrivately
import com.theoriacodex.app.series.NEW_CHAPTERS_CHANNEL
import com.theoriacodex.app.series.SERIES_NOTIFICATION_ID
import com.theoriacodex.app.series.SeriesNotificationActivity
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.CheckedUnit

internal const val NEW_POSTS_CHANNEL = "new_posts"
internal const val SKIPPED_CHANNEL = "skipped_updates"

private const val NEW_POSTS_NOTIFICATION_ID = 10
private const val SKIPPED_NOTIFICATION_ID = 11
private const val NEW_POSTS_NAMED = 8
private const val SKIPPED_NAMED = 5
private const val NAME_LENGTH = 40
private const val SKIPPED_COUNT_EXTRA = "skipped_count"

internal val INBOX_URI: Uri = Uri.parse("theoriacodex://inbox")

internal suspend fun postNewPosts(context: Context, units: List<CheckedUnit>, carried: List<CheckedUnit> = emptyList()): Set<CheckUnitId> {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (units.isEmpty() || !manager.areNotificationsEnabled()) return emptySet()
    manager.createNotificationChannel(NotificationChannel(NEW_POSTS_CHANNEL, "New posts", NotificationManager.IMPORTANCE_DEFAULT))
    if (!manager.canPostOn(NEW_POSTS_CHANNEL)) return emptySet()
    val ordered = units.sortedByDescending { it.comeback }
    val named = ordered + carried.filter { carriedUnit -> manager.shows(NEW_POSTS_NOTIFICATION_ID, NEW_POSTS_CHANNEL) && ordered.none { it.id == carriedUnit.id } }
    postPrivately(context, null, NEW_POSTS_NOTIFICATION_ID) { locked ->
        val builder = inboxNotification(context, NEW_POSTS_CHANNEL).setContentTitle("New posts")
        if (!locked) {
            val names = named.take(NEW_POSTS_NAMED).map { it.title.ellipsized() }
            val more = named.size - names.size
            val lines = if (more > 0) names + "+$more more" else names
            builder.setContentText(lines.joinToString(", ")).setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
        }
        manager.notify(NEW_POSTS_NOTIFICATION_ID, builder.build())
    }
    return ordered.mapTo(HashSet()) { it.id }
}

internal suspend fun postSkipped(context: Context, members: List<CheckedUnit>): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return false
    manager.createNotificationChannel(NotificationChannel(SKIPPED_CHANNEL, "Skipped updates", NotificationManager.IMPORTANCE_LOW))
    if (!manager.canPostOn(SKIPPED_CHANNEL)) return false
    postPrivately(context, null, SKIPPED_NOTIFICATION_ID) { locked ->
        val builder = inboxNotification(context, SKIPPED_CHANNEL)
        if (locked) builder.setContentTitle("Skipped updates")
        else {
            val names = members.take(SKIPPED_NAMED).map { it.title.ellipsized() }
            val more = members.size - names.size
            val lines = if (more > 0) names + "+$more more" else names
            builder.setContentTitle("${members.size} skipped")
                .setContentText(lines.joinToString(", "))
                .setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
                .addExtras(android.os.Bundle().apply { putInt(SKIPPED_COUNT_EXTRA, members.size) })
        }
        manager.notify(SKIPPED_NOTIFICATION_ID, builder.build())
    }
    return true
}

internal fun NotificationManager.canPostOn(channel: String): Boolean =
    areNotificationsEnabled() && (getNotificationChannel(channel)?.importance ?: NotificationManager.IMPORTANCE_NONE) != NotificationManager.IMPORTANCE_NONE

private fun NotificationManager.shows(id: Int, channel: String): Boolean =
    activeNotifications.any { it.id == id && it.tag == null && it.notification.channelId == channel }

internal fun cancelSkipped(context: Context) {
    context.getSystemService(NotificationManager::class.java).cancel(SKIPPED_NOTIFICATION_ID)
}

internal fun shownNotices(context: Context): List<ShownNotice> =
    context.getSystemService(NotificationManager::class.java).activeNotifications.mapNotNull { shown ->
        val kind = when (shown.notification.channelId) {
            NEW_CHAPTERS_CHANNEL -> NoticeKind.SERIES.takeIf { shown.id == SERIES_NOTIFICATION_ID }
            NEW_POSTS_CHANNEL -> NoticeKind.NEW_POSTS
            SKIPPED_CHANNEL -> NoticeKind.SKIPPED
            else -> null
        }
        val extras = shown.notification.extras
        kind?.let {
            ShownNotice(
                it,
                extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                extras.getInt(SKIPPED_COUNT_EXTRA, -1).takeIf { count -> count >= 0 },
            )
        }
    }

private fun inboxNotification(context: Context, channel: String): Notification.Builder {
    val open = PendingIntent.getActivity(
        context,
        0,
        Intent(Intent.ACTION_VIEW, INBOX_URI, context, SeriesNotificationActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_notification_series).setAutoCancel(true).setContentIntent(open)
}

private fun String.ellipsized(): String = if (length <= NAME_LENGTH) this else take(NAME_LENGTH - 1) + "…"
