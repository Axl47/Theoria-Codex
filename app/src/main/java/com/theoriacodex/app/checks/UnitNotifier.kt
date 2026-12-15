package com.theoriacodex.app.checks

import android.app.NotificationManager
import android.content.Context
import com.theoriacodex.app.series.SERIES_NOTIFICATION_ID
import com.theoriacodex.app.series.notifySeriesUpdates
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.CheckedUnit
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.domain.series.SeriesId

internal enum class NoticeKind { SERIES, NEW_POSTS, SKIPPED }

internal data class ShownNotice(val kind: NoticeKind, val title: String?, val text: String?, val count: Int?)

internal interface UnitNotifier {
    suspend fun postSeries(updates: List<SeriesUpdate>): Set<SeriesId>
    suspend fun postNewPosts(units: List<CheckedUnit>, carried: List<CheckedUnit>): Set<CheckUnitId>
    suspend fun postSkipped(members: List<CheckedUnit>): Boolean
    fun cancelSkipped()
    fun cancelSeries(key: String)
    fun showing(): List<ShownNotice>
}

internal class SystemUnitNotifier(private val context: Context) : UnitNotifier {
    override suspend fun postSeries(updates: List<SeriesUpdate>) = notifySeriesUpdates(context, updates)

    override suspend fun postNewPosts(units: List<CheckedUnit>, carried: List<CheckedUnit>) =
        postNewPosts(context, units, carried)

    override suspend fun postSkipped(members: List<CheckedUnit>) = postSkipped(context, members)

    override fun cancelSkipped() = cancelSkipped(context)

    override fun cancelSeries(key: String) =
        context.getSystemService(NotificationManager::class.java).cancel(key, SERIES_NOTIFICATION_ID)

    override fun showing() = shownNotices(context)
}
