package com.pocketlink.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket

/** Route only home-network control sockets directly over Wi-Fi; the user's VPN stays active. */
object LocalNetwork {
    private var watching = false
    fun watch(context: Context, changed: (localChanged: Boolean) -> Unit) {
        if (watching) return
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        var previous = key(manager)
        var defaultNetwork = runCatching { manager.activeNetwork }.getOrNull()
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun update() { val next = key(manager); if (next != previous) { previous = next; changed(true) } }
            override fun onAvailable(network: Network) = update()
            override fun onLost(network: Network) = update()
            override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) = update()
        }
        runCatching {
            manager.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build(), callback)
            watching = true
        }
        runCatching {
            manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (network != defaultNetwork) { defaultNetwork = network; changed(false) }
                }
                override fun onLost(network: Network) {
                    if (network == defaultNetwork) { defaultNetwork = null; changed(false) }
                }
            })
            watching = true
        }
    }

    private fun isLan(caps: NetworkCapabilities?) = caps != null &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

    fun hasLan(): Boolean = runCatching {
        val manager = Hub.app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        manager.allNetworks.any { isLan(manager.getNetworkCapabilities(it)) }
    }.getOrDefault(false)

    fun internetLabel(): String = runCatching {
        val manager = Hub.app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        when {
            caps == null -> "Через интернет"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "Через интернет · VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Через интернет · Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Через интернет · мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Через интернет · Ethernet"
            else -> "Через интернет"
        }
    }.getOrDefault("Через интернет")
    private fun key(manager: ConnectivityManager): String = runCatching {
        manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network)
            if (isLan(caps))
                network.toString() + ":" + manager.getLinkProperties(network)?.linkAddresses?.map { it.toString() }?.sorted()?.joinToString(",") else null
        }.sorted().joinToString(";")
    }.getOrDefault("")
    private fun wifi(): Network? = runCatching {
        val manager = Hub.app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        manager.allNetworks.firstOrNull { network ->
            val caps = manager.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }.getOrNull()
    private fun localRoute(address: InetAddress): Network? {
        val manager = Hub.app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return manager.allNetworks.firstOrNull { network ->
            isLan(manager.getNetworkCapabilities(network)) &&
                manager.getLinkProperties(network)?.routes?.any {
                    !it.hasGateway() && it.destination.prefixLength > 0 && it.destination.contains(address)
                } == true
        }
    }
    fun hasLocalRoute(host: String): Boolean = runCatching {
        val address = android.net.InetAddresses.parseNumericAddress(host)
        address.isLoopbackAddress || localRoute(address) != null
    }.getOrDefault(false)

    fun socket(host: String): Socket {
        val address = runCatching { android.net.InetAddresses.parseNumericAddress(host) }.getOrNull()
        if (address?.isSiteLocalAddress != true) return Socket()
        return runCatching { (localRoute(address) ?: wifi())?.socketFactory?.createSocket() }.getOrNull() ?: Socket()
    }

    fun bind(socket: DatagramSocket) { runCatching { wifi()?.bindSocket(socket) } }
    fun broadcasts(): List<InetAddress> {
        val all = mutableListOf(InetAddress.getByName("255.255.255.255"))
        runCatching {
            val manager = Hub.app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = wifi() ?: return@runCatching
            manager.getLinkProperties(network)?.linkAddresses?.filter { it.address is Inet4Address && it.prefixLength in 1..30 }?.forEach {
                val bytes = it.address.address
                val address = bytes.fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 255) }
                val hostMask = (1L shl (32 - it.prefixLength)) - 1
                val broadcast = address or hostMask
                all += InetAddress.getByAddress(ByteArray(4) { n -> (broadcast shr ((3 - n) * 8)).toByte() })
            }
        }
        return all.distinct()
    }
}
