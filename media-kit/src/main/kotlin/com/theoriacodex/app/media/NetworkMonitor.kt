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
import kotlinx.coroutines.flow.map

class NetworkMonitor(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val initialNetwork = connectivity.activeNetwork
    private val initial = connectivity.getNetworkCapabilities(initialNetwork)
    private val mutableOnline = MutableStateFlow(initial.hasInternet())
    val online: StateFlow<Boolean> = mutableOnline.asStateFlow()
    private val route = MutableStateFlow(snapshot(initialNetwork, initial))
    val meteredChanges = route.map { !it.third }
    val metered: Boolean? get() = route.value.second

    fun allowsVideoPrefetch(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        return capabilities.permitsVideo() && network == connectivity.activeNetwork
    }

    init {
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                mutableOnline.value = capabilities.hasInternet()
                route.value = snapshot(network, capabilities)
            }

            override fun onLost(network: Network) {
                if (route.value.first != network) return
                mutableOnline.value = false
                route.value = snapshot(null, null)
            }
        })
    }

    private fun snapshot(network: Network?, capabilities: NetworkCapabilities?) =
        Triple(network, capabilities?.isMetered(), capabilities?.permitsVideo() == true)

    private fun NetworkCapabilities.permitsVideo() = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !isMetered()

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
