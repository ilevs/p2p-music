package io.github.ilevs.peerlude.cast

import android.annotation.SuppressLint
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

private const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
private const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
private const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"

// Google's Default Media Receiver: plays a URL, available on every Cast device without registering an app.
private const val DEFAULT_RECEIVER = "CC1AD845"
private const val PLATFORM = "receiver-0"
private const val SENDER = "sender-0"

// The virtual connection with the fields Google's own senders put in it. A bare CONNECT is one suspect for an
// Android TV that showed in the list and did nothing (2026-11-30); Chromecasts take either.
private const val CONNECT =
    "{\"type\":\"CONNECT\",\"origin\":{},\"userAgent\":\"Peerlude\",\"senderInfo\":{\"sdkType\":2," +
        "\"version\":\"15.605.1.3\",\"browserVersion\":\"44.0.2403.30\",\"platform\":4," +
        "\"systemVersion\":\"Android\",\"connectionType\":1}}"
private const val CONNECT_TIMEOUT_MS = 5_000
private const val LAUNCH_TIMEOUT_MS = 15_000L
private const val STATUS_RETRY_MS = 1_000L
private const val LOAD_ANSWER_MS = 20_000L
private const val NANOS_PER_MS = 1_000_000L
private const val POLL_MS = 100L

// A TV pings every 5 s and answers each status request; this long without a word, it is gone.
private const val SILENT_TV_MS = 12_000L
private const val MS_PER_SECOND = 1_000.0
private const val METADATA_GENERIC = 0
private const val METADATA_MUSIC = 3
private const val FIELD_SHIFT = 3
private const val WIRE_MASK = 7
private const val FIELD_VERSION = 1
private const val FIELD_SOURCE = 2
private const val FIELD_DESTINATION = 3
private const val FIELD_NAMESPACE = 4
private const val FIELD_PAYLOAD_TYPE = 5
private const val FIELD_PAYLOAD = 6
private const val WIRE_VARINT = 0
private const val WIRE_BYTES = 2
private const val VARINT_BITS = 7
private const val VARINT_LOW = 0x7f
private const val VARINT_MORE = 0x80

/** One message of the Cast protocol, the fields of its protobuf `CastMessage` that a sender uses. */
internal data class CastMessage(
    val source: String,
    val destination: String,
    val namespace: String,
    val payload: String,
)

/** Where the TV's player is, as of [atMs] on the phone's clock. */
internal data class MediaStatus(
    val sessionId: Long,
    val positionMs: Long,
    val isPlaying: Boolean,
    val atMs: Long,
)

/**
 * A Google Cast device (Chromecast, Google TV, TVs with Cast built in), spoken to directly over the open
 * Cast v2 protocol instead of Google Play Services, so it works on phones and head units without them.
 */
class GoogleCastRenderer(
    override val name: String,
    override val host: String,
    private val port: Int,
    private val silentTvMs: Long = SILENT_TV_MS,
) : Renderer {
    override val kind = "Google Cast"
    private var output: DataOutputStream? = null

    @Volatile
    private var socket: SSLSocket? = null

    @Volatile
    private var transportId: String? = null

    @Volatile
    private var sessionId: String? = null

    @Volatile
    private var status: MediaStatus? = null

    @Volatile
    private var loadError: String? = null

    @Volatile
    private var mediaAnswered = false

    // What plays, loaded again where it was when the connection drops; null once closed.
    @Volatile
    private var playing: CastMedia? = null

    // The player was closed on the TV itself (its remote, another app): not ours to start again.
    @Volatile
    private var closedOnTv = false

    @Volatile
    private var heardAt = 0L

    // What the TV last said it runs, for the error when the media receiver does not start.
    @Volatile
    private var runningApps = "no answer"

    override fun load(
        media: CastMedia,
        positionMs: Long,
    ) {
        playing = media
        closedOnTv = false
        val transport = transportId ?: launch()
        status = null
        val metadata =
            JSONObject()
                .put("metadataType", if (media.isLive) METADATA_GENERIC else METADATA_MUSIC)
                .put("title", media.title)
                .put("albumName", media.album)
        media.coverUrl?.let { metadata.put("images", JSONArray().put(JSONObject().put("url", it))) }
        val content =
            JSONObject()
                .put("contentId", media.url)
                .put("contentType", media.mime)
                .put("streamType", if (media.isLive) "LIVE" else "BUFFERED")
                .put("metadata", metadata)
        // The live video: HLS of MPEG-TS segments, audio inside; said outright so the receiver need not guess.
        if (media.isLive) content.put("hlsSegmentFormat", "ts").put("hlsVideoSegmentFormat", "mpeg2_ts")
        loadError = null
        send(
            transport,
            NS_MEDIA,
            request("LOAD").put("media", content).put("autoplay", true).put("currentTime", positionMs / MS_PER_SECOND),
        )
        // The receiver answers a LOAD it cannot play (URL out of reach, format it lacks) with LOAD_FAILED; waited
        // for so the user hears why instead of silence. A slow torrent just runs out the wait and plays later.
        // A TV fallen silent is not waited for: the next status request connects again.
        waitUntil(LOAD_ANSWER_MS) { status != null || loadError != null || nowMs - heardAt > silentTvMs }
        loadError?.let { throw IOException("Cast: $it") }
    }

    override fun play() = mediaCommand(request("PLAY"))

    override fun pause() = mediaCommand(request("PAUSE"))

    override fun seek(positionMs: Long) = mediaCommand(request("SEEK").put("currentTime", positionMs / MS_PER_SECOND))

    override fun positionMs(): Long? {
        if (closedOnTv) throw IOException("Cast: the player was closed on $name")
        // A TV switched off or gone from the Wi-Fi may leave the socket open, only silent.
        if (transportId != null && nowMs - heardAt > silentTvMs) {
            runCatching { socket?.close() }
            transportId = null
        }
        val media = playing
        val before = status?.let { it.positionMs + if (it.isPlaying) nowMs - it.atMs else 0L } ?: 0L
        // The connection dropped (Wi-Fi, the TV asleep): connected again, the same media from where it was.
        if (transportId == null && media != null) load(media, if (media.isLive) 0L else before)
        // The status request doubles as the heartbeat that keeps the device from dropping the connection.
        send(PLATFORM, NS_HEARTBEAT, JSONObject().put("type", "PING"))
        transportId?.let { send(it, NS_MEDIA, request("GET_STATUS")) }
        val known = status ?: return null
        return known.positionMs + if (known.isPlaying) nowMs - known.atMs else 0L
    }

    override fun close() {
        playing = null
        sessionId?.let { runCatching { send(PLATFORM, NS_RECEIVER, request("STOP").put("sessionId", it)) } }
        runCatching { socket?.close() }
        // The next load starts the receiver again instead of sending to the stopped one.
        transportId = null
    }

    private fun mediaCommand(message: JSONObject) {
        val transport = transportId ?: return
        val session = status?.sessionId ?: return
        send(transport, NS_MEDIA, message.put("mediaSessionId", session))
    }

    /** Opens the connection and starts the Default Media Receiver; returns its transport id to send media to. */
    private fun launch(): String {
        runCatching { socket?.close() }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(CastDeviceTrust), null) }
        val plain = LocalNetwork.sockets.createSocket()
        plain.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        val connected = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
        connected.startHandshake()
        socket = connected
        output = DataOutputStream(connected.outputStream)
        val input = DataInputStream(connected.inputStream)
        heardAt = nowMs
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val bytes = ByteArray(input.readInt())
                    input.readFully(bytes)
                    heardAt = nowMs
                    onMessage(decodeCastMessage(bytes))
                }
            }
            if (socket === connected) transportId = null
        }
        runningApps = "no answer"
        send(PLATFORM, NS_CONNECTION, JSONObject(CONNECT))
        send(PLATFORM, NS_RECEIVER, request("LAUNCH").put("appId", DEFAULT_RECEIVER))
        // Some TVs leave a LAUNCH of the app already showing unanswered; their status names its transport.
        // A TV still stopping the previous receiver drops the LAUNCH and answers without it: launched again.
        val deadline = nowMs + LAUNCH_TIMEOUT_MS
        while (transportId == null && nowMs < deadline) {
            waitUntil(STATUS_RETRY_MS) { transportId != null }
            if (transportId == null && runningApps != "no answer") {
                send(PLATFORM, NS_RECEIVER, request("LAUNCH").put("appId", DEFAULT_RECEIVER))
            }
            if (transportId == null) send(PLATFORM, NS_RECEIVER, request("GET_STATUS"))
        }
        val transport = transportId ?: throw IOException("Cast: $name did not start the media receiver ($runningApps)")
        send(transport, NS_CONNECTION, JSONObject(CONNECT))
        // A receiver app that has started but not loaded yet drops a LOAD without a word: wait until it answers.
        mediaAnswered = false
        val ready = nowMs + LAUNCH_TIMEOUT_MS
        while (!mediaAnswered && nowMs < ready) {
            send(transport, NS_MEDIA, request("GET_STATUS"))
            val asked = nowMs
            while (!mediaAnswered && nowMs - asked < STATUS_RETRY_MS) Thread.sleep(POLL_MS)
        }
        return transport
    }

    private fun onMessage(message: CastMessage) {
        val json = runCatching { JSONObject(message.payload) }.getOrNull() ?: return
        when (json.optString("type")) {
            "PING" -> {
                runCatching { send(message.source, NS_HEARTBEAT, JSONObject().put("type", "PONG")) }
            }

            "RECEIVER_STATUS" -> {
                runningApps = json.optJSONObject("status")?.optJSONArray("applications")?.toString() ?: "no app"
                val app = defaultReceiver(json)
                if (app == null && transportId != null) closedOnTv = true
                transportId = app?.optString("transportId")
                sessionId = app?.optString("sessionId")
            }

            "MEDIA_STATUS" -> {
                mediaAnswered = true
                val media = json.optJSONArray("status")?.optJSONObject(0) ?: return
                // A track the receiver failed to play ends up idle with this reason, not always with LOAD_FAILED.
                if (media.optString("idleReason") == "ERROR") loadError = media.toString()
                status = mediaStatus(media)
            }

            "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> {
                loadError = json.toString()
            }
        }
    }

    @Synchronized
    private fun send(
        destination: String,
        namespace: String,
        payload: JSONObject,
    ) {
        val stream = output ?: throw IOException("Cast: not connected to $name")
        val bytes = encodeCastMessage(CastMessage(SENDER, destination, namespace, payload.toString()))
        stream.writeInt(bytes.size)
        stream.write(bytes)
        stream.flush()
    }
}

private val requestIds = AtomicInteger()

// The JVM's monotonic clock rather than SystemClock, so the protocol runs in unit tests against a fake receiver.
internal val nowMs get() = System.nanoTime() / NANOS_PER_MS

internal fun request(type: String) = JSONObject().put("type", type).put("requestId", requestIds.incrementAndGet())

internal fun mediaStatus(json: JSONObject) =
    MediaStatus(
        sessionId = json.optLong("mediaSessionId"),
        positionMs = (json.optDouble("currentTime", 0.0) * MS_PER_SECOND).toLong(),
        isPlaying = json.optString("playerState") == "PLAYING",
        atMs = nowMs,
    )

/** The transport id of the Default Media Receiver if it runs; another app on the TV means it does not. */
internal fun defaultReceiver(json: JSONObject): JSONObject? {
    val apps = json.optJSONObject("status")?.optJSONArray("applications") ?: return null
    return (0 until apps.length()).map { apps.getJSONObject(it) }.firstOrNull {
        it.optString("appId") ==
            DEFAULT_RECEIVER
    }
}

// Cast devices present certificates of Google's private device CA, which no public trust store holds. The device
// was found on the local network by mDNS, and the connection carries only playback commands, no user data.
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
private object CastDeviceTrust : X509TrustManager {
    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ) {
        // Not a server.
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ) {
        // See above: no public CA vouches for a Cast device.
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

internal fun encodeCastMessage(message: CastMessage): ByteArray {
    val out = ByteArrayOutputStream()
    out.varintField(FIELD_VERSION, 0) // CASTV2_1_0
    out.stringField(FIELD_SOURCE, message.source)
    out.stringField(FIELD_DESTINATION, message.destination)
    out.stringField(FIELD_NAMESPACE, message.namespace)
    out.varintField(FIELD_PAYLOAD_TYPE, 0) // STRING
    out.stringField(FIELD_PAYLOAD, message.payload)
    return out.toByteArray()
}

internal fun decodeCastMessage(bytes: ByteArray): CastMessage {
    val strings = mutableMapOf<Int, String>()
    val input = bytes.inputStream()
    while (input.available() > 0) {
        val key = input.readVarint()
        when (key.toInt() and WIRE_MASK) {
            WIRE_VARINT -> {
                input.readVarint()
            }

            WIRE_BYTES -> {
                val field = input.readExactly(input.readVarint())
                strings[key.toInt() shr FIELD_SHIFT] = String(field, Charsets.UTF_8)
            }

            else -> {
                throw IOException("Cast: unexpected protobuf wire type in $key")
            }
        }
    }
    return CastMessage(
        source = strings[FIELD_SOURCE].orEmpty(),
        destination = strings[FIELD_DESTINATION].orEmpty(),
        namespace = strings[FIELD_NAMESPACE].orEmpty(),
        payload = strings[FIELD_PAYLOAD].orEmpty(),
    )
}

private fun ByteArrayOutputStream.varintField(
    field: Int,
    value: Int,
) {
    writeVarint((field shl FIELD_SHIFT or WIRE_VARINT).toLong())
    writeVarint(value.toLong())
}

private fun ByteArrayOutputStream.stringField(
    field: Int,
    value: String,
) {
    val bytes = value.toByteArray()
    writeVarint((field shl FIELD_SHIFT or WIRE_BYTES).toLong())
    writeVarint(bytes.size.toLong())
    write(bytes)
}

private fun ByteArrayOutputStream.writeVarint(value: Long) {
    var left = value
    while (left >= VARINT_MORE) {
        write((left and VARINT_LOW.toLong() or VARINT_MORE.toLong()).toInt())
        left = left ushr VARINT_BITS
    }
    write(left.toInt())
}

private fun InputStream.readVarint(): Long {
    var value = 0L
    var shift = 0
    do {
        val byte = read()
        if (byte < 0) throw IOException("Cast: truncated message")
        value = value or ((byte and VARINT_LOW).toLong() shl shift)
        shift += VARINT_BITS
    } while (byte and VARINT_MORE != 0)
    return value
}

private fun InputStream.readExactly(count: Long): ByteArray {
    val bytes = ByteArray(count.toInt())
    if (read(bytes) != bytes.size) throw IOException("Cast: truncated message")
    return bytes
}
