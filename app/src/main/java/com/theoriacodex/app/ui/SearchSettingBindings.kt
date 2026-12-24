package com.theoriacodex.app.ui

import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.settings.SettingsLink
import com.theoriacodex.app.series.openExtensions
import com.theoriacodex.app.settings.SettingBinding
import com.theoriacodex.app.settings.SettingsAction

internal fun TheoriaShell.openSettingBinding(binding: SettingBinding, openHiddenTags: () -> Unit) = when (binding) {
    is SettingBinding.Settings ->
        if (binding.page == SettingsPage.STATS_COMPARE) compareStats() else openSettings(SettingsLink(binding.page, binding.sheet))
    is SettingBinding.HomeControl -> openSettings(SettingsLink(search = binding.setting.title))
    SettingBinding.HiddenTags -> openHiddenTags()
    SettingBinding.WhatsNew -> owners.settings.onAction(SettingsAction.OpenChangelog)
    SettingBinding.Extensions -> openExtensions()
    SettingBinding.Switch, SettingBinding.InSearch, SettingBinding.InViewer -> Unit
}
