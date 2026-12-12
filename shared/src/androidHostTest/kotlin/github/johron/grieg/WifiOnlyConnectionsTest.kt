package github.johron.grieg

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class WifiOnlyConnectionsTest {
    private lateinit var connectivity: ConnectivityManager
    private val opened = mutableListOf<Network>()
    private val url = URL("https://music.example/rest/ping.view")
    private val connection = object : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
    }
    private lateinit var policy: WifiOnlyConnections

    @Before
    fun setup() {
        connectivity = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        shadowOf(connectivity).clearAllNetworks()
        policy = WifiOnlyConnections(connectivity) { network, requested ->
            assertEquals(url, requested)
            opened += network
            connection
        }
    }

    private fun network(id: Int, transport: Int, metered: Boolean = false,
        vpn: Boolean = false, cellular: Boolean = false): Network {
        val network = ShadowNetwork.newInstance(id)
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            if (transport == NetworkCapabilities.TRANSPORT_WIFI) ConnectivityManager.TYPE_WIFI else ConnectivityManager.TYPE_MOBILE,
            0, true, true)
        shadowOf(connectivity).addNetwork(network, info)
        val caps = NetworkCapabilities()
        val shadowCaps = shadowOf(caps)
        shadowCaps.addTransportType(transport)
        if (!metered) shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        else shadowCaps.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        if (vpn) {
            shadowCaps.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            shadowCaps.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } else shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        if (cellular) shadowCaps.addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(connectivity).setNetworkCapabilities(network, caps)
        return network
    }

    private fun assertBlocked() {
        val count = opened.size
        try {
            policy.open(url)
            throw AssertionError("Network request should have been blocked")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("Wi-Fi only"))
        }
        assertEquals(count, opened.size)
    }

    @Test
    fun offlineAndCellularOnlyNeverOpenAConnection() {
        assertBlocked()
        network(1, NetworkCapabilities.TRANSPORT_CELLULAR)
        assertBlocked() // Even unmetered cellular must not be used.
    }

    @Test
    fun connectionIsExplicitlyBoundToWifiEvenWhenCellularIsAvailable() {
        network(1, NetworkCapabilities.TRANSPORT_CELLULAR)
        val wifi = network(2, NetworkCapabilities.TRANSPORT_WIFI)
        assertSame(connection, policy.open(url))
        assertEquals(listOf(wifi), opened)
    }

    @Test
    fun wifiLossDoesNotFallBackToCellularAndReconnectUsesNewWifi() {
        network(1, NetworkCapabilities.TRANSPORT_CELLULAR)
        val wifi = network(2, NetworkCapabilities.TRANSPORT_WIFI)
        policy.open(url)
        shadowOf(connectivity).removeNetwork(wifi)
        assertBlocked()
        val reconnected = network(3, NetworkCapabilities.TRANSPORT_WIFI)
        policy.open(url)
        assertEquals(listOf(wifi, reconnected), opened)
    }

    @Test
    fun meteredWifiVpnAndMixedCellularTransportsAreRejected() {
        network(1, NetworkCapabilities.TRANSPORT_WIFI, metered = true)
        assertBlocked()
        shadowOf(connectivity).clearAllNetworks()
        network(2, NetworkCapabilities.TRANSPORT_WIFI, vpn = true)
        assertBlocked()
        shadowOf(connectivity).clearAllNetworks()
        network(3, NetworkCapabilities.TRANSPORT_WIFI, cellular = true)
        assertBlocked()
    }

    @Test
    fun missingOrChangedCapabilitiesFailClosed() {
        val wifi = network(1, NetworkCapabilities.TRANSPORT_WIFI)
        policy.open(url)
        val caps = NetworkCapabilities()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(connectivity).setNetworkCapabilities(wifi, caps)
        assertBlocked()
        shadowOf(connectivity).setNetworkCapabilities(wifi, null)
        assertBlocked()
    }
}
