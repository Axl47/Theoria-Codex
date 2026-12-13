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
internal fun SettingsSearchField(query: String, onQuery: (String?) -> Unit) {
    val focus = remember { FocusRequester() }
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        placeholder = { Text("Search settings") },
        singleLine = true,
        leadingIcon = {
            IconButton(onClick = { onQuery(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, "Clear") }
        },
    )
    LaunchedEffect(focus) { focus.requestFocus() }
}

@Composable
internal fun SettingsFeatures.SettingsSearchResults(
    query: String,
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onProfile: () -> Unit,
) {
    val entries = searchSettingEntries(state.settings, hiddenSettings(), onAction) { binding ->
        when (binding) {
            is SettingBinding.Settings -> onAction(SettingsAction.OpenPage(binding.page, binding.sheet))
            SettingBinding.Extensions -> onOpenExtensions?.invoke()
            SettingBinding.WhatsNew -> onAction(SettingsAction.OpenChangelog)
            SettingBinding.Switch, SettingBinding.HiddenTags, SettingBinding.InViewer, SettingBinding.InSearch -> Unit
        }
    }
    val results = matchOmnibox(entries, query, capPerKind = entries.size)
    val needle = query.trim()
    val rows = buildList<@Composable () -> Unit> {
        if ("Recommendation profile".contains(needle, ignoreCase = true)) add { ProfileRow(state, onProfile) }
        if ("Open links in Theoria".contains(needle, ignoreCase = true)) add { OpenLinksRow() }
        if (appLock != null && "App lock".contains(needle, ignoreCase = true)) add(appLock)
        results.forEach { item -> add { SettingResult(item) } }
    }
    if (rows.isEmpty()) {
        Text("No matching settings", Modifier.padding(12.dp))
        return
    }
    SettingsGroup(null) {
        rows.forEachIndexed { index, row ->
            if (index > 0) SettingsRowDivider()
            row()
        }
    }
}

private fun SettingsFeatures.hiddenSettings() = setOfNotNull(
    SettingDestinations.Home.id,
    SettingDestinations.HiddenTags.id,
    SettingDestinations.Sites.id.takeIf { sites == null },
    SettingDestinations.PictureTags.id.takeIf { pictures == null },
    SettingDestinations.Backup.id.takeIf { backup == null },
    SettingDestinations.Diagnostics.id.takeUnless { showDiagnostics },
    SettingDestinations.Extensions.id.takeIf { onOpenExtensions == null },
    SettingToggles.SeriesDeleteAfterReading.id.takeUnless { showSeries },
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
