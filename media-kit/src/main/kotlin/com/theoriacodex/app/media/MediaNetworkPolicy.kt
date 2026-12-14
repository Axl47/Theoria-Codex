package com.theoriacodex.app.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
