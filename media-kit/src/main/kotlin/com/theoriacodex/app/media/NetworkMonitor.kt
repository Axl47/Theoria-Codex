package com.theoriacodex.app.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

class NetworkMonitor(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val initial = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
    private val mutableOnline = MutableStateFlow(initial.hasInternet())
    val online: StateFlow<Boolean> = mutableOnline.asStateFlow()
    private val mutableMetered = MutableStateFlow(initial?.isMetered())
    val meteredChanges: StateFlow<Boolean?> = mutableMetered.asStateFlow()
    val metered: Boolean? get() = mutableMetered.value

    init {
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                mutableOnline.value = capabilities.hasInternet()
                mutableMetered.value = capabilities.isMetered()
            }

            override fun onLost(network: Network) {
                mutableOnline.value = false
                mutableMetered.value = null
            }
        })
    }

    private fun NetworkCapabilities.isMetered(): Boolean = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

    private fun NetworkCapabilities?.hasInternet(): Boolean =
        this != null && hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

fun Flow<Boolean>.reconnections(): Flow<Unit> = flow {
    var wasOnline: Boolean? = null
    collect { online ->
        if (online && wasOnline == false) emit(Unit)
        wasOnline = online
    }
}
