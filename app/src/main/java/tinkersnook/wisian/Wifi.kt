package tinkersnook.wisian

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Whether downloads would use mobile data. */
object Wifi {
    /**
     * True when the active network is metered and no working, unmetered Wi-Fi connection is available. A VPN hides
     * the Wi-Fi behind it and can make the active network look metered, so every connection is checked.
     */
    @Suppress("DEPRECATION")
    fun onMobileData(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (!cm.isActiveNetworkMetered) return false
        for (network in cm.allNetworks) {
            val c = cm.getNetworkCapabilities(network) ?: continue
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ) return false
        }
        return true
    }
}
