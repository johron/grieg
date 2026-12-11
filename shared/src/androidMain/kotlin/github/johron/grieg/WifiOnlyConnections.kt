package github.johron.grieg

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** No default-network sockets or DNS: a lost Wi-Fi network cannot fall back to cellular. */
class WifiOnlyConnections(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    fun open(url: URL): HttpURLConnection {
        val wifi = connectivity.allNetworks.firstOrNull { network ->
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@firstOrNull false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } ?: throw IOException("Wi-Fi only: connect to unmetered Wi-Fi. Mobile data is never used.")
        // Network.openConnection also resolves DNS on this network. Do not use URL.openConnection
        // or process-wide network binding, which can silently affect unrelated requests.
        return wifi.openConnection(url) as HttpURLConnection
    }
}
