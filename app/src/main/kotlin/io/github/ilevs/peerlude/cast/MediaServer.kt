package io.github.ilevs.peerlude.cast

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

private const val BUFFER_BYTES = 64 * 1024
private const val ANY_PORT = 9
private const val BYTE_MASK = 0xff

// Samsung and LG refuse a stream without these; flags: streaming transfer, byte seek, DLNA 1.5.
private const val DLNA_HEADERS =
    "transferMode.dlna.org: Streaming\r\n" +
        "contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n"

// A Cast receiver is a web page on Google's origin: its player fetches HLS by XHR, which needs this header.
internal const val CORS_HEADERS = "Access-Control-Allow-Origin: *\r\n"

/** A media file opened at a position: the [length] left from there and its bytes. */
class MediaStream(
    val length: Long,
    val input: InputStream,
)

/**
 * Serves the playing track to a TV on the local network: plain HTTP with byte ranges, which DLNA renderers,
 * Chromecast and Roku all fetch. The TV reads through the same sources as the phone's player, so a torrent
 * track plays on the TV while it downloads. Only published tracks are served, under random paths, and what
 * [live] answers for (the karaoke video).
 */
class MediaServer(
    private val live: (path: String, output: OutputStream) -> Boolean = { _, _ -> false },
    private val open: (uri: String, position: Long) -> MediaStream,
) {
    private val published = ConcurrentHashMap<String, Pair<String, String>>()
    private val served = ConcurrentHashMap<String, Long>()
    private val server by lazy { ServerSocket(0).also { socket -> thread(isDaemon = true) { accept(socket) } } }

    /** The URL of [path] on this server for a TV reached through [localAddress]. */
    fun url(
        path: String,
        localAddress: String,
    ) = "http://$localAddress:${server.localPort}$path"

    /** The URL at which a TV reached through [localAddress] gets [uri] as [mime]; the extension helps TVs. */
    fun publish(
        uri: String,
        mime: String,
        extension: String,
        localAddress: String,
    ): String {
        val path = "/${UUID.randomUUID()}.$extension"
        published[path] = uri to mime
        return "http://$localAddress:${server.localPort}$path"
    }

    /** Bytes of [url] the TV has fetched, or null when it has not asked for it at all. */
    fun bytesServed(url: String): Long? = served[URI(url).path]

    private fun accept(socket: ServerSocket) {
        while (true) {
            val client = socket.accept()
            // A TV that hangs up mid-track is normal and must not take the app down with it.
            thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
        }
    }

    private fun serve(client: Socket) {
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
        val request = reader.readLine()?.split(' ') ?: return
        val headers = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList()
        val range = headers.firstOrNull { it.startsWith("range:", ignoreCase = true) }?.let(::parseRange)
        val output = client.getOutputStream()
        if (request[0] == "OPTIONS") {
            val preflight =
                "HTTP/1.1 204 No Content\r\n" + CORS_HEADERS + "Access-Control-Allow-Methods: GET, HEAD\r\n" +
                    "Access-Control-Allow-Headers: *\r\nContent-Length: 0\r\n\r\n"
            output.write(preflight.toByteArray(Charsets.ISO_8859_1))
            return
        }
        if (!live(request.getOrNull(1).orEmpty(), output)) serveFile(request, range, output)
    }

    private fun serveFile(
        request: List<String>,
        range: Pair<Long, Long?>?,
        output: OutputStream,
    ) {
        val path = request.getOrNull(1).orEmpty()
        val (uri, mime) = published[path] ?: ("" to "")
        if (uri.isNotEmpty()) served.merge(path, 0L, Long::plus)
        val start = range?.first ?: 0L
        val media = uri.takeIf { it.isNotEmpty() }?.let { runCatching { open(it, start) }.getOrNull() }
        if (media == null) {
            output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            return
        }
        media.input.use { input ->
            val total = start + media.length
            val end = minOf(range?.second ?: (total - 1), total - 1)
            val head =
                (if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n") +
                    "Content-Type: $mime\r\nContent-Length: ${end - start + 1}\r\nAccept-Ranges: bytes\r\n" +
                    (if (range != null) "Content-Range: bytes $start-$end/$total\r\n" else "") +
                    DLNA_HEADERS + CORS_HEADERS + "Connection: close\r\n\r\n"
            output.write(head.toByteArray(Charsets.ISO_8859_1))
            if (request[0] !=
                "HEAD"
            ) {
                copy(input, output, end - start + 1) { served.merge(path, it.toLong(), Long::plus) }
            }
            output.flush()
        }
    }
}

internal fun copy(
    input: InputStream,
    output: OutputStream,
    count: Long,
    onWrite: (Int) -> Unit = {},
) {
    val buffer = ByteArray(BUFFER_BYTES)
    var left = count
    while (left > 0) {
        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        if (read < 0) return
        output.write(buffer, 0, read)
        onWrite(read)
        left -= read
    }
}

/** `Range: bytes=100-` or `bytes=100-199` as (100, null) or (100, 199); other forms are served whole. */
internal fun parseRange(header: String): Pair<Long, Long?>? {
    val match = Regex("""bytes=(\d+)-(\d*)""").find(header) ?: return null
    return match.groupValues[1].toLong() to match.groupValues[2].toLongOrNull()
}

/** This phone's address on the network that leads to [host]: a UDP connect picks the route and sends nothing. */
internal fun localAddressFacing(host: String): String =
    DatagramSocket().use {
        LocalNetwork.bind(it)
        it.connect(InetAddress.getByName(host), ANY_PORT)
        requireNotNull(it.localAddress.hostAddress)
    }

/** Opens [uri] at [position] through the player's own [sources], as a stream for [MediaServer]. */
@OptIn(UnstableApi::class)
fun openMedia(
    sources: DataSource.Factory,
    uri: String,
    position: Long,
): MediaStream {
    val source = sources.createDataSource()
    val size =
        source.open(
            DataSpec
                .Builder()
                .setUri(uri)
                .setPosition(position)
                .build(),
        )
    val input =
        object : InputStream() {
            override fun read(): Int {
                val byte = ByteArray(1)
                return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and BYTE_MASK
            }

            override fun read(
                buffer: ByteArray,
                offset: Int,
                length: Int,
            ): Int = source.read(buffer, offset, length).let { if (it == C.RESULT_END_OF_INPUT) -1 else it }

            override fun close() = source.close()
        }
    return MediaStream(size, input)
}
