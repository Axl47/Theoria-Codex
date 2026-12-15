package com.theoriacodex.app.settings

import androidx.compose.runtime.Composable
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsHeader
import com.theoriacodex.app.ui.components.SettingsPageColumn
import com.theoriacodex.app.ui.components.SettingsRowDivider
import com.theoriacodex.app.ui.components.SwitchRow
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.data.repository.SettingToggle
import com.theoriacodex.data.repository.SettingToggles

@Composable
internal fun ControlsPage(state: SettingsUiState, onAction: (SettingsAction) -> Unit, onBack: () -> Unit) {
    SettingsPageColumn {
        SettingsHeader(SettingDestinations.Controls.title, onBack)
        SettingsGroup("Search") {
            PreferenceSwitch(SettingToggles.OldSearchBar, state, onAction)
        }
        SettingsGroup("Viewer") {
            PreferenceSwitch(SettingToggles.InstantSeek, state, onAction)
            SettingsRowDivider()
            PreferenceSwitch(SettingToggles.InvertScrollDirection, state, onAction)
        }
    }
}

@Composable
internal fun PreferenceSwitch(toggle: SettingToggle, state: SettingsUiState, onAction: (SettingsAction) -> Unit) {
    SwitchRow(toggle, state.settings) { onAction(SettingsAction.SetToggle(toggle, it)) }
}
