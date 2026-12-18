package com.theoriacodex.app.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

interface MediaNetworkOwner {
    val mediaNetworkMetered: Boolean
    val videoPrefetchAllowed: Boolean get() = !mediaNetworkMetered
    val mediaNetworkMeteredChanges: Flow<Boolean> get() = flowOf(mediaNetworkMetered)
}

fun Context.isMediaNetworkMetered(): Boolean =
    (applicationContext as? MediaNetworkOwner)?.mediaNetworkMetered
        ?: (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered
        ?: true

internal fun Context.allowsVideoPrefetch() =
    (applicationContext as? MediaNetworkOwner)?.videoPrefetchAllowed ?: !isMediaNetworkMetered()

fun Context.mediaNetworkMeteredChanges(): Flow<Boolean> =
    (applicationContext as? MediaNetworkOwner)?.mediaNetworkMeteredChanges ?: flow { emit(isMediaNetworkMetered()) }

@Composable
fun rememberMediaNetworkMetered(): State<Boolean> {
    val context = LocalContext.current
    return remember(context) { context.mediaNetworkMeteredChanges() }
        .collectAsStateWithLifecycle(remember(context) { context.isMediaNetworkMetered() })
}

fun videoQualityLabel(quality: com.theoriacodex.domain.model.VideoQuality): String = when (quality) {
    com.theoriacodex.domain.model.VideoQuality.AUTO -> "Auto"
    com.theoriacodex.domain.model.VideoQuality.DATA_SAVER -> "Data saver"
    com.theoriacodex.domain.model.VideoQuality.BEST -> "Best available"
}

internal fun Context.animationExportNetworkBlock(settings: com.theoriacodex.data.repository.CacheSettings): String? {
    val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
    val metered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
    val roaming = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) == false
    return if (blockedAnimationExport(settings, metered, roaming)) {
        "Connect to an allowed network or change download preferences, then retry."
    } else null
}
