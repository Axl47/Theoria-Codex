package com.theoriacodex.app.viewer

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus

internal class ViewerDemandMoment(val demandedAtMs: Long, val resolvedAtMs: Long?)

internal class ViewerMediaDemand(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var eligibleAt: Long? = null
    private var shownAt: Long? = null
    private var resolvedAt: Long? = null
    private var pending = false
    private var settled = false

    fun observe(active: Boolean, preloading: Boolean, resolution: ViewerResolutionStatus) {
        if (eligibleAt == null && (active || preloading)) eligibleAt = clock()
        if (shownAt == null && active) shownAt = clock()
        if (pending && resolution == ViewerResolutionStatus.RESOLVED && eligibleAt != null && resolvedAt == null) resolvedAt = clock()
        pending = resolution.pending
    }

    fun claim(readsAheadFreely: Boolean): ViewerDemandMoment? {
        if (settled) return null
        val demandedAt = (if (readsAheadFreely) eligibleAt else shownAt ?: eligibleAt) ?: return null
        if (!pending) settled = true
        return ViewerDemandMoment(demandedAt, resolvedAt?.takeIf { it >= demandedAt })
    }
}

@Composable
internal fun rememberViewerMediaDemand(key: ViewerMediaKey, active: Boolean, preloading: Boolean, resolution: ViewerResolutionStatus): ViewerMediaDemand {
    val demand = remember(key) { ViewerMediaDemand() }
    SideEffect { demand.observe(active, preloading, resolution) }
    return demand
}
