package io.github.ilevs.peerlude.cast

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.w3c.dom.Element
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.resume

private const val SSDP_HOST = "239.255.255.250"
private const val SSDP_PORT = 1900
private const val SSDP_WAIT_MS = 3_000L
private const val RECEIVE_TIMEOUT_MS = 250
private const val PACKET_BYTES = 2048
private const val NSD_WAIT_MS = 4_000L
private const val CAST_SERVICE = "_googlecast._tcp"
private const val ST_DLNA = "urn:schemas-upnp-org:service:AVTransport:1"
private const val ST_ROKU = "roku:ecp"

/** Finds TVs on the local network: DLNA renderers and Rokus by SSDP, Cast devices by mDNS. */
class Discovery(
    private val nsd: NsdManager,
    private val http: OkHttpClient,
    private val io: CoroutineDispatcher,
) {
    suspend fun find(): List<Renderer> =
        coroutineScope {
            val cast = async { runCatching { castDevices() }.getOrDefault(emptyList()) }
            val ssdp =
                withContext(io) {
                    runCatching { ssdpSearch(listOf(ST_DLNA, ST_ROKU)) }
                        .getOrDefault(emptyList())
                        .mapNotNull { (target, location) -> runCatching { describe(target, location) }.getOrNull() }
                }
            (cast.await() + ssdp).distinctBy { it.kind to it.host }
        }

    private fun describe(
        target: String,
        location: String,
    ): Renderer? {
        val host = location.toHttpUrl().host
        return if (target == ST_ROKU) roku(host) else dlna(host, location)
    }

    private fun dlna(
        host: String,
        location: String,
    ): Renderer? {
        val device = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(get(location).byteInputStream())
        val name = device.getElementsByTagName("friendlyName").item(0)?.textContent ?: host
        val services = device.getElementsByTagName("service")
        val control =
            (0 until services.length)
                .map { services.item(it) as Element }
                .firstOrNull { it.text("serviceType").startsWith("urn:schemas-upnp-org:service:AVTransport") }
                ?.text("controlURL") ?: return null
        return DlnaRenderer(name, host, requireNotNull(location.toHttpUrl().resolve(control)).toString(), http)
    }

    private fun roku(host: String): Renderer {
        val info = get("http://$host:8060/query/device-info")
        val name = Regex("<(?:user-device-name|friendly-device-name)>([^<]+)<").find(info)?.groupValues?.get(1)
        return RokuRenderer(name ?: "Roku", host, http)
    }

    private fun get(url: String): String =
        http.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string().orEmpty() }

    @Suppress("DEPRECATION") // resolveService and host: their replacements need API 34, minSdk is 26
    private suspend fun castDevices(): List<Renderer> {
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = NsdListener { found.trySend(it) }
        nsd.discoverServices(CAST_SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        val devices = mutableListOf<Renderer>()
        try {
            withTimeoutOrNull(NSD_WAIT_MS) {
                // One at a time: before API 34 a second resolve while one runs fails.
                for (service in found) {
                    val info = resolve(service) ?: continue
                    val name = info.attributes["fn"]?.toString(Charsets.UTF_8) ?: info.serviceName
                    info.host?.hostAddress?.let { devices += GoogleCastRenderer(name, it, info.port) }
                }
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return devices
    }

    @Suppress("DEPRECATION") // see castDevices
    private suspend fun resolve(service: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { continuation ->
            nsd.resolveService(
                service,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(
                        serviceInfo: NsdServiceInfo,
                        errorCode: Int,
                    ) = continuation.resume(null)

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) = continuation.resume(serviceInfo)
                },
            )
        }
}

private class NsdListener(
    private val onFound: (NsdServiceInfo) -> Unit,
) : NsdManager.DiscoveryListener {
    override fun onServiceFound(serviceInfo: NsdServiceInfo) = onFound(serviceInfo)

    override fun onStartDiscoveryFailed(
        serviceType: String,
        errorCode: Int,
    ) {
        // Nothing found then; the list stays empty.
    }

    override fun onStopDiscoveryFailed(
        serviceType: String,
        errorCode: Int,
    ) {
        // Discovery ends with the scan anyway.
    }

    override fun onDiscoveryStarted(serviceType: String) {
        // Results come through onServiceFound.
    }

    override fun onDiscoveryStopped(serviceType: String) {
        // Nothing to clean up.
    }

    override fun onServiceLost(serviceInfo: NsdServiceInfo) {
        // The scan is short, a device lost during it is listed anyway and fails on connect.
    }
}

internal fun Element.text(tag: String) =
    getElementsByTagName(tag)
        .item(0)
        ?.textContent
        ?.trim()
        .orEmpty()

/** SSDP M-SEARCH for [targets]: each answer's search target and description URL. */
internal fun ssdpSearch(
    targets: List<String>,
    waitMs: Long = SSDP_WAIT_MS,
): List<Pair<String, String>> =
    DatagramSocket().use { socket ->
        socket.soTimeout = RECEIVE_TIMEOUT_MS
        val group = InetAddress.getByName(SSDP_HOST)
        targets.forEach { target ->
            val search =
                "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_HOST:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\nST: $target\r\n\r\n"
            val bytes = search.toByteArray()
            // UDP gets lost; TVs answer the same search once anyway.
            repeat(2) { socket.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT)) }
        }
        val answers = mutableSetOf<Pair<String, String>>()
        val deadline = System.currentTimeMillis() + waitMs
        val buffer = ByteArray(PACKET_BYTES)
        while (System.currentTimeMillis() < deadline) {
            val packet = DatagramPacket(buffer, buffer.size)
            if (runCatching { socket.receive(packet) }.isFailure) continue
            parseSsdp(String(packet.data, 0, packet.length, Charsets.UTF_8))?.let(answers::add)
        }
        answers.toList()
    }

/** An SSDP answer's `ST` and `LOCATION` headers, or null if either is missing. */
internal fun parseSsdp(answer: String): Pair<String, String>? {
    val headers =
        answer
            .lines()
            .mapNotNull { line -> line.split(':', limit = 2).takeIf { it.size == 2 } }
            .associate { (name, value) -> name.trim().lowercase() to value.trim() }
    val target = headers["st"]
    val location = headers["location"]
    return if (target != null && location != null) target to location else null
}
