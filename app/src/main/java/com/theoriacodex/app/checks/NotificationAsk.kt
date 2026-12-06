package com.theoriacodex.app.checks

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.ui.TheoriaShell
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun NotificationAskEffect(shell: TheoriaShell) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(shell) {
        var before: Int? = null
        combine(
            shell.data.settingsRepository.observeSettings().map { it.followedCreators.size },
            shell.data.savedSearches.observeSavedSearches().map { it.size },
        ) { creators, searches -> creators + searches }.distinctUntilChanged().collect { count ->
            val was = before
            before = count
            val permission = Manifest.permission.POST_NOTIFICATIONS
            if (was != null && count > was && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) ask.launch(permission)
        }
    }
}
