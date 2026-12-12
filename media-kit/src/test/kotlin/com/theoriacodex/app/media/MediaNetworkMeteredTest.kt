package com.theoriacodex.app.media

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MediaNetworkMeteredTest {
    @Test
    @Config(application = MeteredOwner::class)
    fun `media reads the application's kept metered state instead of asking the system (ADR 0102)`() {
        val owner = RuntimeEnvironment.getApplication() as MeteredOwner
        activeNetwork(ConnectivityManager.TYPE_WIFI)
        owner.mediaNetworkMetered = true
        assertTrue(owner.isMediaNetworkMetered())

        activeNetwork(ConnectivityManager.TYPE_MOBILE)
        owner.mediaNetworkMetered = false
        assertFalse(owner.isMediaNetworkMetered())
    }

    @Test
    fun `the monitor keeps the default network's metered state from its callback (ADR 0102)`() {
        val monitor = NetworkMonitor(RuntimeEnvironment.getApplication())
        val callback = shadowOf(connectivity()).networkCallbacks.single()
        val network = ShadowNetwork.newInstance(1)

        callback.onCapabilitiesChanged(network, capabilities())
        assertEquals(true, monitor.metered)

        callback.onCapabilitiesChanged(network, capabilities(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertEquals(false, monitor.metered)

        callback.onLost(network)
        assertEquals(null, monitor.metered)
    }

    @Test
    fun `video dispatch sees metered and lost networks before callbacks arrive (ADR 0275)`() {
        activeNetwork(ConnectivityManager.TYPE_WIFI)
        val monitor = NetworkMonitor(RuntimeEnvironment.getApplication())
        val network = checkNotNull(connectivity().activeNetwork)
        val system = shadowOf(connectivity())
        val unmetered = capabilities(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        system.networkCallbacks.single().onCapabilitiesChanged(network, unmetered)
        system.setNetworkCapabilities(network, unmetered)
        assertTrue(monitor.allowsVideoPrefetch())
        system.setNetworkCapabilities(network, capabilities())
        assertFalse(monitor.allowsVideoPrefetch())
        system.setActiveNetworkInfo(null)
        assertFalse(monitor.allowsVideoPrefetch())
        assertEquals(false, monitor.metered)
    }

    private fun capabilities(vararg extra: Int): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also { capabilities ->
        (listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET) + extra.toList()).forEach { shadowOf(capabilities).addCapability(it) }
    }

    private fun activeNetwork(type: Int) {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(connectivity()).setActiveNetworkInfo(info)
    }

    private fun connectivity(): ConnectivityManager =
        RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)

    class MeteredOwner : Application(), MediaNetworkOwner {
        override var mediaNetworkMetered = false
    }
}
