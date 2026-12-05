package com.theoriacodex.app.settings.sites

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.settings.SettingsSitesEntry
import com.theoriacodex.app.source.SiteChecks

@Composable
internal fun rememberCustomSitesEntry(container: TheoriaAppContainer, checks: SiteChecks): SettingsSitesEntry {
    val owner = viewModel(key = "custom-sites") {
        CustomSitesViewModel(container.customSites, checks, removalScope = container.applicationScope)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { owner.acceptSetupRequests() } }
    val state by owner.state.collectAsStateWithLifecycle()
    return SettingsSitesEntry(summary = customSitesSummary(state.shownSites)) { onBack, accounts ->
        CustomSitesScreen(state, accounts, owner::onAction, onBack)
    }
}
