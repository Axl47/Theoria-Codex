package com.theoriacodex.app.settings.sites

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.settings.SettingsSitesEntry
import com.theoriacodex.app.settings.builtInAccounts
import com.theoriacodex.app.ui.LeaveWhenOnTop
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.app.ui.rememberVisitOwner
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.launch

@Composable
internal fun rememberCustomSitesEntry(shell: TheoriaShell, entry: BackStackEntry): SettingsSitesEntry {
    val sites by shell.container.customSites.sites.collectAsStateWithLifecycle()
    return SettingsSitesEntry(customSitesSummary(sites)) { accounts ->
        val owner = customSites(shell, entry)
        val state by owner.state.collectAsStateWithLifecycle()
        CustomSitesScreen(
            state, accounts, owner::onAction,
            onOpenBuiltIn = { shell.backStack.push(AppScreen.BuiltInSite(it)) },
            onBack = { shell.backStack.pop() },
        )
    }
}

@Composable
internal fun BuiltInSiteDestination(shell: TheoriaShell, entry: BackStackEntry, source: SourceKey) {
    val owner = customSites(shell, entry)
    val state by owner.state.collectAsStateWithLifecycle()
    val settings by shell.owners.settings.state.collectAsStateWithLifecycle()
    val accounts = builtInAccounts(settings.accounts, shell.owners.settings::onAction)
    BuiltInSiteScreen(state, source, accounts, owner::onAction) { shell.backStack.pop() }
}

@Composable
internal fun SiteFormDestination(shell: TheoriaShell, entry: BackStackEntry) {
    val owner = customSites(shell, entry)
    val state by owner.state.collectAsStateWithLifecycle()
    viewModel { SiteFormPage { owner.formPageGone(entry.id) } }
    if (state.form == null) LeaveWhenOnTop(shell, entry)
    SiteFormScreen(state, owner::onAction)
}

private class SiteFormPage(private val gone: () -> Unit) : ViewModel() {
    override fun onCleared() = gone()
}

@Composable
private fun customSites(shell: TheoriaShell, entry: BackStackEntry): CustomSitesViewModel {
    val container = shell.container
    val owner = viewModel(rememberVisitOwner(entry), key = "custom-sites") {
        CustomSitesViewModel(container.customSites, shell.owners.siteChecks, removalScope = container.applicationScope)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            launch { owner.acceptSetupRequests() }
            owner.formOpenings.collect {
                val stack = shell.backStack
                if (stack.current.screen != AppScreen.SiteForm) stack.push(AppScreen.SiteForm)
                owner.formPageShown(stack.current.id)
            }
        }
    }
    return owner
}
