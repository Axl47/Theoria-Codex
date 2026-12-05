package com.theoriacodex.app.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

interface MediaNetworkOwner {
    val mediaNetworkMetered: Boolean
}

fun Context.isMediaNetworkMetered(): Boolean =
    (applicationContext as? MediaNetworkOwner)?.mediaNetworkMetered
        ?: (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered
        ?: true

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
