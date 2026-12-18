package com.theoriacodex.app.media

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.SystemClock
import com.theoriacodex.app.MainActivity
import com.theoriacodex.app.R
import com.theoriacodex.app.applock.postPrivately
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class EpisodeClipService : Service() {
    private val scope = MainScope()
    private var watching: Job? = null
    private var latestStartId = 0
    private val watch = EpisodeClipWatch(SUBMIT_GRACE_MS)
    private var shown: Triple<Long, Int?, Boolean>? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        intent?.getStringArrayExtra(EXTRA_MARKERS)?.let { markers ->
            watch.expect(markers.toList(), intent.getBooleanExtra(EXTRA_RETRIED, false), SystemClock.uptimeMillis())
        }
        startForeground(CLIP_NOTIFICATION_ID, clipNotification(this, null, null), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        if (watching?.isActive != true) watching = scope.launch { watchClips() }
        return START_NOT_STICKY
    }

    private suspend fun watchClips() {
        val downloads = (application as TheoriaAppContainerOwner).awaitAppContainer().features.postDownloads
        while (true) {
            val seen = latestStartId
            withTimeoutOrNull(SUBMIT_GRACE_MS) {
                downloads.batches.first(watch::hasWork)
            }
            downloads.batches.transformWhile { batches -> emit(batches); batches.activeClips().isNotEmpty() }
                .collect { batches -> showClips(downloads, batches) }
            if (latestStartId != seen || !watch.done(downloads.batches.value, SystemClock.uptimeMillis())) continue
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(seen)
            return
        }
    }

    private suspend fun showClips(downloads: PostDownloads, batches: List<PostDownloadBatch>) {
        watch.finished(batches, SystemClock.uptimeMillis()).forEach { notifyClipOutcome(downloads, it) }
        val clip = batches.activeClips().firstOrNull() ?: return
        val locked = appLockEnabled(this)
        val showing = Triple(clip.id, clip.encodedPercent, locked)
        if (shown == showing) return
        shown = showing
        getSystemService(NotificationManager::class.java)
            .notify(CLIP_NOTIFICATION_ID, clipNotification(this, clip.request.post.title.takeUnless { locked }, clip.encodedPercent))
    }

    private suspend fun notifyClipOutcome(downloads: PostDownloads, item: PostDownloadItem) {
        when (item.status) {
            PostDownloadStatus.SAVED -> downloads.localFile(item)?.let { file ->
                postPrivately(this, CLIP_OUTCOME_TAG, item.id.toInt()) { notifyClipSaved(this, item, file, it) }
            }
            PostDownloadStatus.FAILED -> postPrivately(this, CLIP_OUTCOME_TAG, item.id.toInt()) { notifyClipFailed(this, item, it) }
            else -> Unit
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context, markers: List<String>, retried: Boolean) {
            val intent = Intent(context, EpisodeClipService::class.java)
                .putExtra(EXTRA_MARKERS, markers.toTypedArray())
                .putExtra(EXTRA_RETRIED, retried)
            try {
                context.startForegroundService(intent)
            } catch (_: ForegroundServiceStartNotAllowedException) {
                Unit
            }
        }
    }
}

private fun clipNotificationBuilder(context: Context): Notification.Builder {
    context.getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(CLIPS_CHANNEL, "Clips", NotificationManager.IMPORTANCE_LOW))
    return Notification.Builder(context, CLIPS_CHANNEL).setSmallIcon(R.drawable.ic_notification_series)
}

private fun clipNotification(context: Context, title: String?, percent: Int?): Notification =
    clipNotificationBuilder(context)
        .setContentTitle(title?.takeIf(String::isNotBlank) ?: "Clipping")
        .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true)
        .setProgress(PERCENT, percent ?: 0, percent == null)
        .build()

internal fun notifyClipSaved(context: Context, item: PostDownloadItem, file: DownloadedPostFile, locked: Boolean) {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    val share = PendingIntent.getActivity(context, item.id.toInt(), ClipShareActivity.intent(context, file),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    manager.notify(CLIP_OUTCOME_TAG, item.id.toInt(), clipNotificationBuilder(context)
        .setContentTitle("Clip saved")
        .setContentText(item.request.post.title.takeUnless { locked })
        .setContentIntent(share)
        .setAutoCancel(true)
        .build())
}

internal fun notifyClipFailed(context: Context, item: PostDownloadItem, locked: Boolean) {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    manager.notify(CLIP_OUTCOME_TAG, item.id.toInt(), clipNotificationBuilder(context)
        .setContentTitle("Clip failed")
        .setContentText(if (locked) null else item.message ?: item.request.post.title)
        .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setAutoCancel(true)
        .build())
}

private const val EXTRA_MARKERS = "markers"
private const val EXTRA_RETRIED = "retried"
internal const val CLIPS_CHANNEL = "episode-clips"
private const val CLIP_NOTIFICATION_ID = 5_800
internal const val CLIP_OUTCOME_TAG = "episode-clip"
private const val PERCENT = 100
private const val SUBMIT_GRACE_MS = 10_000L
