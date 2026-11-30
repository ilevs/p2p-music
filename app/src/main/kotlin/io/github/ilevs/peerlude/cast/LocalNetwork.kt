package io.github.ilevs.peerlude.cast

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * The Wi-Fi or Ethernet network the TVs are on. A VPN on the phone takes every socket by default, the LAN
 * addresses too, so a TV found by mDNS or SSDP times out on connect; sockets to TVs are bound to this network.
 * Unset (in JVM tests, or before [watch]) the system's default route is used.
 */
object LocalNetwork {
    @Volatile
    internal var network: Network? = null
    private var connectivity: ConnectivityManager? = null

    fun watch(manager: ConnectivityManager) {
        connectivity = manager
        val request =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build() // the builder's default capabilities include NOT_VPN
        manager.registerNetworkCallback(
            request,
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(available: Network) {
                    network = available
                }

                override fun onLost(lost: Network) {
                    if (network == lost) network = null
                }
            },
        )
    }

    /** True when a VPN holds the default route, the usual reason a LAN device cannot be reached. */
    val behindVpn: Boolean
        get() =
            connectivity
                ?.let { it.getNetworkCapabilities(it.activeNetwork) }
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    internal fun bind(socket: DatagramSocket) {
        network?.bindSocket(socket)
    }

    /** Opens TCP sockets on the local network; OkHttp takes it once, so it looks the network up per socket. */
    val sockets: SocketFactory =
        object : SocketFactory() {
            private val current get() = network?.socketFactory ?: getDefault()

            override fun createSocket(): Socket = current.createSocket()

            override fun createSocket(
                host: String?,
                port: Int,
            ): Socket = current.createSocket(host, port)

            override fun createSocket(
                host: String?,
                port: Int,
                localHost: InetAddress?,
                localPort: Int,
            ): Socket = current.createSocket(host, port, localHost, localPort)

            override fun createSocket(
                host: InetAddress?,
                port: Int,
            ): Socket = current.createSocket(host, port)

            override fun createSocket(
                address: InetAddress?,
                port: Int,
                localAddress: InetAddress?,
                localPort: Int,
            ): Socket = current.createSocket(address, port, localAddress, localPort)
        }
}
