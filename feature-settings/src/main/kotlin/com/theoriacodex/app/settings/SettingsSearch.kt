package com.theoriacodex.app.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.search.omnibox.OmniboxEntry
import com.theoriacodex.app.search.omnibox.matchOmnibox
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsRow
import com.theoriacodex.app.ui.components.SettingsRowDivider
import com.theoriacodex.app.ui.components.SettingsTarget
import com.theoriacodex.app.ui.components.SwitchRow
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.data.repository.SettingToggles

@Composable
internal fun SettingsSearchField(query: String, onQuery: (String) -> Unit, onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        placeholder = { Text("Search settings") },
        singleLine = true,
        leadingIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, "Clear") }
        },
    )
    LaunchedEffect(focus) { if (query.isEmpty()) focus.requestFocus() }
}

@Composable
internal fun SettingsHost.SettingsSearchResults(
    query: String,
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onSheet: (SettingsSheet) -> Unit,
    onProfile: () -> Unit,
) {
    val entries = searchSettingEntries(state.settings, hiddenSettings(), onAction) { binding ->
        when (binding) {
            is SettingBinding.Settings -> when (binding.page) {
                SettingsPage.HOME -> binding.sheet?.let(onSheet)
                SettingsPage.STATS_COMPARE -> onCompareStats()
                else -> onOpen(SettingsLink(binding.page, binding.sheet))
            }
            SettingBinding.Extensions -> series?.onOpenExtensions?.invoke()
            SettingBinding.WhatsNew -> onAction(SettingsAction.OpenChangelog)
            is SettingBinding.HomeControl, SettingBinding.Switch, SettingBinding.HiddenTags, SettingBinding.InViewer, SettingBinding.InSearch -> Unit
        }
    }
    val results = matchOmnibox(entries, query, capPerKind = entries.size)
    if (results.isEmpty()) {
        Text("No matching settings", Modifier.padding(12.dp))
        return
    }
    SettingsGroup(null) {
        results.forEachIndexed { index, item ->
            if (index > 0) SettingsRowDivider()
            when (item.title) {
                SettingDestinations.Profile.title -> ProfileRow(state, onProfile)
                SettingDestinations.OpenLinks.title -> OpenLinksRow()
                SettingDestinations.AppLock.title -> appLock?.invoke()
                else -> SettingResult(item)
            }
        }
    }
}

private fun SettingsHost.hiddenSettings() = setOfNotNull(
    SettingDestinations.Home.id,
    SettingDestinations.AppLock.id.takeIf { appLock == null },
    SettingDestinations.HiddenTags.id,
    SettingDestinations.Sites.id.takeIf { sites == null },
    SettingDestinations.PictureTags.id.takeIf { pictures == null },
    SettingDestinations.Backup.id.takeIf { backup == null },
    SettingDestinations.Diagnostics.id.takeIf { diagnostics == null },
    SettingDestinations.Extensions.id.takeIf { series == null },
    SettingToggles.SeriesDeleteAfterReading.id.takeIf { series == null },
)

@Composable
private fun SettingResult(item: OmniboxEntry) {
    when (item) {
        is OmniboxEntry.Toggle -> SwitchRow(item.title, item.checked, description = item.description, onCheckedChange = item.set)
        is OmniboxEntry.Action -> SettingsRow(
            item.title, value = item.detail, onClick = item.run,
            target = if (item.detail == null) SettingsTarget.PAGE else SettingsTarget.CHOICE,
        )
    }
}
