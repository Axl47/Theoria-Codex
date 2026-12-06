package com.theoriacodex.data.checks

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class UnitAlert(
    @SerialName("pending") val pending: Int = 0,
    @SerialName("since") val since: Long? = null,
    @SerialName("announcedAt") val announcedAt: Long? = null,
    @SerialName("baselineAt") val baselineAt: Long? = null,
    @SerialName("listed") val listed: Boolean = false,
    @SerialName("witness") val witness: String? = null,
) {
    fun reset(): UnitAlert = copy(pending = 0, since = null, listed = false)

    fun counted(comeback: Boolean, now: Long): UnitAlert =
        if (comeback) copy(pending = 1, since = now, listed = false) else copy(pending = pending + 1, since = since ?: now)
}

object UnitAlertRules {
    const val IGNORED_AFTER_MS = 30L * 24 * 60 * 60 * 1000
    const val HIATUS_MS = 60L * 24 * 60 * 60 * 1000
    const val SKIPPED_CHECK_WAIT_MS = 2L * 24 * 60 * 60 * 1000
    const val IGNORED_NOTIFICATIONS = 3

    fun ignored(alert: UnitAlert?, now: Long): Boolean =
        alert != null && alert.pending >= IGNORED_NOTIFICATIONS && alert.since?.let { now - it >= IGNORED_AFTER_MS } == true

    fun effective(alert: UnitAlert?, witness: String?): UnitAlert = when {
        alert == null -> UnitAlert(witness = witness)
        alert.witness != witness -> alert.reset().copy(witness = witness)
        else -> alert
    }

    fun skipped(unit: CheckedUnit, alert: UnitAlert?, now: Long): Boolean = unit.unread > 0 && ignored(effective(alert, unit.witness), now)

    fun skippedCheckDue(checkedAt: Long?, now: Long): Boolean =
        checkedAt == null || now - checkedAt !in 0 until SKIPPED_CHECK_WAIT_MS
}
