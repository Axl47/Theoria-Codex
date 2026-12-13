package com.theoriacodex.app.ui

import com.theoriacodex.app.series.openExtensions
import com.theoriacodex.app.settings.SettingBinding
import com.theoriacodex.app.settings.SettingsAction

internal fun TheoriaShell.openSettingBinding(binding: SettingBinding, openHiddenTags: () -> Unit) = when (binding) {
    is SettingBinding.Settings -> openSettings(binding.page, binding.sheet)
    is SettingBinding.HomeControl -> openSettings(initialSearch = binding.setting.title)
    SettingBinding.HiddenTags -> openHiddenTags()
    SettingBinding.WhatsNew -> owners.settings.onAction(SettingsAction.OpenChangelog)
    SettingBinding.Extensions -> openExtensions()
    SettingBinding.Switch, SettingBinding.InSearch, SettingBinding.InViewer -> Unit
}
