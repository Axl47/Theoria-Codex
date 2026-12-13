package com.theoriacodex.app.settings

import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.theoriacodex.app.ui.components.SettingsRow
import com.theoriacodex.app.ui.components.SettingsTarget
import com.theoriacodex.data.repository.SettingDestinations

@Composable
fun OpenLinksRow() {
    val context = LocalContext.current
    var summary by remember { mutableStateOf(context.openLinksSummary()) }
    LifecycleResumeEffect(context) {
        summary = context.openLinksSummary()
        onPauseOrDispose {}
    }
    SettingsRow(SettingDestinations.OpenLinks.title, icon = Icons.Default.Link, value = summary, target = SettingsTarget.SYSTEM, onClick = {
        context.startActivity(
            Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, "package:${context.packageName}".toUri()),
        )
    })
}

private fun Context.openLinksSummary(): String {
    val state = getSystemService(DomainVerificationManager::class.java)?.getDomainVerificationUserState(packageName)
    val hosts = state?.hostToStateMap.orEmpty()
    val allowed = if (state?.isLinkHandlingAllowed == true) hosts.values.count { it != DomainVerificationUserState.DOMAIN_STATE_NONE } else 0
    return openLinksSummary(allowed, hosts.size)
}

fun openLinksSummary(allowed: Int, total: Int): String = when (allowed) {
    0 -> "Off"
    total -> "All sites"
    else -> "$allowed of $total sites"
}
