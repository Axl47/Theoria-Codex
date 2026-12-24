package com.theoriacodex.app.checks

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.series.anythingToCheck
import com.theoriacodex.app.ui.TheoriaShell
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf

@Composable
internal fun NotificationAskEffect(shell: TheoriaShell) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(shell) {
        val store = shell.data.uiRestoreRepository
        if (store.wereNotificationsAsked()) return@LaunchedEffect
        val settings = shell.data.settingsRepository.observeSettings()
        val anySeries = shell.container.series?.repository?.observeHasFollowed() ?: flowOf(false)
        val followsAnything = anythingToCheck(anySeries, settings, shell.data.savedSearches.observeSavedSearches(), anyExtensions = flowOf(false))
        combine(followsAnything, settings) { follows, current -> follows && current.seriesUpdateInterval.hours != null }.first { it }
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) ask.launch(permission)
        store.setNotificationsAsked()
    }
}
