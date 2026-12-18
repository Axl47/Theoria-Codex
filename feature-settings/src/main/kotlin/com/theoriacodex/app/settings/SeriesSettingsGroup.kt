package com.theoriacodex.app.settings

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.theoriacodex.app.ui.components.CountBadge
import com.theoriacodex.app.ui.components.SettingsTarget
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsRow
import com.theoriacodex.app.ui.components.SettingsRowDivider
import com.theoriacodex.data.repository.SettingChoices
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.data.repository.SettingToggles
import com.theoriacodex.domain.series.ExtensionAlerts

@Composable
internal fun SeriesSettingsGroup(
    state: SettingsUiState,
    showSeries: Boolean,
    onAction: (SettingsAction) -> Unit,
) {
    SettingsGroup(if (showSeries) "Series & updates" else "Updates") {
        val interval = state.settings.seriesUpdateInterval
        val silenced = notificationSettingsOpener() != null && interval.hours != null
        SettingsRow(
            SettingChoices.SeriesUpdates.title, icon = Icons.Default.Notifications,
            value = if (silenced) NOTIFICATIONS_OFF else seriesUpdateIntervalLabel(interval),
            target = SettingsTarget.CHOICE,
            onClick = { onAction(SettingsAction.OpenPage(SettingsPage.HOME, SettingsSheet.SERIES_UPDATES)) },
        )
        SettingsRowDivider()
        PreferenceSwitch(SettingToggles.CheckUpdatesOnWifiOnly, state, onAction)
        if (showSeries) {
            SettingsRowDivider()
            PreferenceSwitch(SettingToggles.SeriesDeleteAfterReading, state, onAction)
        }
    }
}

@Composable
internal fun ExtensionsRow(alerts: ExtensionAlerts, onOpen: () -> Unit) {
    SettingsRow(
        SettingDestinations.Extensions.title,
        alerts.lines.joinToString("\n"),
        Icons.Default.Extension,
        onClick = onOpen,
        trailing = if (alerts.count > 0) {
            {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CountBadge(alerts.count)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            null
        },
        summaryMaxLines = Int.MAX_VALUE,
    )
}

@Composable
internal fun notificationSettingsOpener(): (() -> Unit)? {
    val context = LocalContext.current
    var notificationsOn by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        notificationsOn = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    if (notificationsOn) return null
    return { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
}
