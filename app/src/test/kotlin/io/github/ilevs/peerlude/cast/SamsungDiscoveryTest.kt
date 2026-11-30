package io.github.ilevs.peerlude.cast

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import kotlin.concurrent.thread

/**
 * A Samsung TV on the same network, as ilia's was missing from the list: it answers an SSDP search only for the
 * MediaRenderer device type or root devices, never for the AVTransport service, and describes itself as Tizen does.
 */
class SamsungDiscoveryTest {
    private val description = MockWebServer()
    private val tv = MulticastSocket(null)

    @After
    fun stop() {
        tv.close()
        description.shutdown()
    }

    @Test
    fun findsASamsungTv() {
        description.enqueue(MockResponse().setBody(SAMSUNG_DMR))
        tv.reuseAddress = true
        tv.bind(InetSocketAddress(1900))
        val group = InetSocketAddress(InetAddress.getByName("239.255.255.250"), 0)
        NetworkInterface
            .getNetworkInterfaces()
            .toList()
            .filter { it.isUp && it.supportsMulticast() && it.inetAddresses.toList().any { a -> a is Inet4Address } }
            .forEach { runCatching { tv.joinGroup(group, it) } }
        val location = description.url("/dmr").toString()
        val searches = mutableListOf<String>()
        thread(isDaemon = true) {
            val buffer = ByteArray(2048)
            while (!tv.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                runCatching { tv.receive(packet) }.onFailure { return@thread }
                val search = String(packet.data, 0, packet.length)
                val target = Regex("ST: (\\S+)").find(search)?.groupValues?.get(1)
                synchronized(searches) { searches += "$target from ${packet.socketAddress}" }
                if (target == "urn:schemas-upnp-org:device:MediaRenderer:1" || target == "upnp:rootdevice") {
                    val answer = "HTTP/1.1 200 OK\r\nST: $target\r\nLOCATION: $location\r\n\r\n"
                    tv.send(DatagramPacket(answer.toByteArray(), answer.length, packet.socketAddress))
                }
            }
        }
        val started = System.nanoTime()
        val found = ssdpRenderers(OkHttpClient(), waitMs = 2_000)
        println("METRIC cast_dlna_discovery_ms=${(System.nanoTime() - started) / 1_000_000}")
        val networks =
            NetworkInterface.getNetworkInterfaces().toList().map {
                "${it.name} up=${it.isUp} ${it.inetAddresses.toList()}"
            }
        val seen = "TV heard: $searches; descriptions served: ${description.requestCount}; networks: $networks"
        println(seen)
        assertEquals(seen, listOf("[TV] Samsung Q60 Series (55)"), found.map { it.name })
        assertEquals("DLNA", found.single().kind)
    }
}

private const val SAMSUNG_DMR =
    "<?xml version=\"1.0\"?><root xmlns='urn:schemas-upnp-org:device-1-0' xmlns:sec='http://www.sec.co.kr/dlna'" +
        " xmlns:dlna='urn:schemas-dlna-org:device-1-0'><specVersion><major>1</major><minor>0</minor></specVersion>" +
        "<device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>" +
        "<dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC><friendlyName>[TV] Samsung Q60 Series (55)</friendlyName>" +
        "<manufacturer>Samsung Electronics</manufacturer><modelName>QE55Q60TAU</modelName>" +
        "<sec:ProductCap>Y2020,WebURIPlayable,NavigateInPause,ScreenMirroringP2PMAC=</sec:ProductCap><serviceList>" +
        "<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>" +
        "<serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>" +
        "<controlURL>/upnp/control/RenderingControl1</controlURL></service>" +
        "<service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>" +
        "<serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>" +
        "<controlURL>/upnp/control/ConnectionManager1</controlURL></service>" +
        "<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>" +
        "<serviceId>urn:upnp-org:serviceId:AVTransport</serviceId><controlURL>/upnp/control/AVTransport1</controlURL>" +
        "<eventSubURL>/upnp/event/AVTransport1</eventSubURL><SCPDURL>/AVTransport_1.xml</SCPDURL></service>" +
        "</serviceList></device></root>"
