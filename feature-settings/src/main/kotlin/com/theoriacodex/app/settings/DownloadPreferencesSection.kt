package com.theoriacodex.app.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.theoriacodex.app.media.videoQualityLabel
import com.theoriacodex.app.ui.components.ActionMenuSheet
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsHeader
import com.theoriacodex.app.ui.components.SettingsPageColumn
import com.theoriacodex.app.ui.components.SettingsRow
import com.theoriacodex.app.ui.components.SettingsRowDivider
import com.theoriacodex.app.ui.components.SettingsTarget
import com.theoriacodex.data.repository.SeriesUpdateInterval
import com.theoriacodex.data.repository.SettingChoice
import com.theoriacodex.data.repository.SettingChoices
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.data.repository.SettingToggles

@Composable
internal fun DownloadsPage(state: SettingsUiState, onAction: (SettingsAction) -> Unit, onBack: () -> Unit) {
    SettingsPageColumn {
        SettingsHeader(SettingDestinations.Downloads.title, onBack)
        SettingsGroup(null) {
            SettingsRow(
                SettingChoices.DownloadQuality.title, value = videoQualityLabel(state.settings.cache.downloadQuality),
                target = SettingsTarget.CHOICE,
                onClick = { onAction(SettingsAction.OpenPage(SettingsPage.DOWNLOADS, SettingsSheet.DOWNLOAD_QUALITY)) },
            )
            SettingsRowDivider()
            PreferenceSwitch(SettingToggles.DownloadsOverMetered, state, onAction)
            SettingsRowDivider()
            PreferenceSwitch(SettingToggles.DownloadsOverRoaming, state, onAction)
        }
    }
}

@Composable
internal fun SettingsChoiceSheet(state: SettingsUiState, onAction: (SettingsAction) -> Unit) {
    val sheet = state.sheet ?: return
    val dismiss = { onAction(SettingsAction.OpenPage(sheet.parent)) }
    val select = { action: SettingsAction -> onAction(action); dismiss() }
    ActionMenuSheet(dismiss) {
        when (sheet) {
            SettingsSheet.DOWNLOAD_QUALITY -> ChoiceRows(SettingChoices.DownloadQuality, state, ::videoQualityLabel, select)
            SettingsSheet.SERIES_UPDATES -> {
                ChoiceRows(SettingChoices.SeriesUpdates, state, ::seriesUpdateIntervalLabel, select)
                notificationSettingsOpener()?.let { open ->
                    TextButton(onClick = open) { Text("Notification settings") }
                }
            }
        }
    }
}

@Composable
private fun <T> ChoiceRows(choice: SettingChoice<T>, state: SettingsUiState, label: (T) -> String, onAction: (SettingsAction) -> Unit) {
    Text(choice.title, style = MaterialTheme.typography.titleMedium)
    val selected = choice.read(state.settings)
    choice.options.forEach { option ->
        SettingsRow(
            label(option),
            onClick = { onAction(SettingsAction.SetChoice(choice, option)) },
            trailing = { if (option == selected) Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.primary) },
        )
    }
}

const val NOTIFICATIONS_OFF = "Notifications off"

fun seriesUpdateIntervalLabel(interval: SeriesUpdateInterval): String = interval.hours?.let { "$it hours" } ?: "Off"
