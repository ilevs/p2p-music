package io.github.ilevs.peerlude.cast

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread

/**
 * A Cast device on the CI machine, as a Chromecast or an Android TV behaves on the wire: TLS with a certificate
 * no public CA signed, a virtual connection before anything else, the Default Media Receiver started by LAUNCH,
 * and a LOAD it plays only if it can fetch the URL itself with the declared type. CI was green while real TVs
 * stayed silent, because nothing fetched what the phone offered; this receiver does.
 */
class FakeCastReceiverTest {
    private val track = ByteArray(200_000) { it.toByte() }
    private val media =
        MediaServer { _, position ->
            MediaStream(track.size - position, track.inputStream(position.toInt(), track.size - position.toInt()))
        }
    private val devices = mutableListOf<FakeCastDevice>()

    private fun device(
        failsAsIdle: Boolean = false,
        silentStatusRequests: Int = 0,
        ignoresLaunch: Boolean = false,
        dropsLaunchAfterStop: Boolean = false,
    ) = FakeCastDevice(failsAsIdle, silentStatusRequests, ignoresLaunch, dropsLaunchAfterStop).also { devices += it }

    @After
    fun stop() = devices.forEach(FakeCastDevice::close)

    @Test
    fun playsATrackTheReceiverFetchedItself() {
        val url = media.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
        val device = device()
        val renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device.port)
        val started = System.nanoTime()
        renderer.load(CastMedia(url, "audio/flac", "flac", "Time", "Album", null), 0)
        println("METRIC cast_load_to_receiver_playing_ms=${(System.nanoTime() - started) / 1_000_000}")
        assertEquals(listOf("CONNECT", "LAUNCH", "CONNECT", "LOAD"), device.received)
        assertTrue("the CONNECT carries the sender's description", device.connect.has("userAgent"))
        assertEquals("audio/flac", device.fetchedType)
        assertNotNull(renderer.positionMs())
        assertEquals(track.size.toLong(), media.bytesServed(url))
        renderer.close()
    }

    // A TV kept silent when the karaoke video came into the session that played the track, and back.
    @Test
    fun startsTheReceiverAgainWhenTheTrackAndTheKaraokeVideoSwitch() {
        val track = media.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
        val live = media.publish("karaoke", "application/x-mpegURL", "m3u8", "127.0.0.1")
        val video = CastMedia(live, "application/x-mpegURL", "m3u8", "Karaoke", null, null, isLive = true)
        val device = device()
        val renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device.port)
        val audio = CastMedia(track, "audio/flac", "flac", "Time", "Album", null)
        renderer.load(audio, 0)
        for ((name, next) in listOf("video" to video, "audio" to audio)) {
            val started = System.nanoTime()
            renderer.close()
            renderer.load(next, 0)
            println("METRIC cast_switch_to_${name}_ms=${(System.nanoTime() - started) / 1_000_000}")
            assertEquals(next.mime, device.fetchedType)
        }
        val session = listOf("CONNECT", "LAUNCH", "CONNECT", "LOAD")
        assertEquals(session + "STOP" + session + "STOP" + session, device.received)
        assertEquals("s-1", device.stopped)
        renderer.close()
    }

    // The Haier TV, still stopping the track's receiver, dropped the karaoke's LAUNCH and reported no app.
    @Test
    fun launchesAgainWhenTheTvIsStillStoppingTheReceiver() {
        val url = media.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
        val device = device(dropsLaunchAfterStop = true)
        val renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device.port)
        val audio = CastMedia(url, "audio/flac", "flac", "Time", "Album", null)
        renderer.load(audio, 0)
        val started = System.nanoTime()
        renderer.close()
        renderer.load(audio, 0)
        println("METRIC cast_relaunch_after_dropped_launch_ms=${(System.nanoTime() - started) / 1_000_000}")
        assertEquals(3, device.received.count { it == "LAUNCH" })
        renderer.close()
    }

    @Test
    fun waitsForAReceiverAppThatStartsSlowly() {
        val url = media.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
        val device = device(silentStatusRequests = 2)
        val renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device.port)
        renderer.load(CastMedia(url, "audio/flac", "flac", "Time", "Album", null), 0)
        assertEquals("audio/flac", device.fetchedType)
        renderer.close()
    }

    @Test
    fun findsTheReceiverAppByStatusWhenTheLaunchGoesUnanswered() {
        val url = media.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
        val device = device(ignoresLaunch = true)
        val renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device.port)
        renderer.load(CastMedia(url, "audio/flac", "flac", "Time", "Album", null), 0)
        assertEquals("audio/flac", device.fetchedType)
        renderer.close()
    }

    @Test
    fun saysWhyWhenTheReceiverGoesIdleWithAnError() {
        val url = media.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
        val renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device(failsAsIdle = true).port)
        val error = runCatching { renderer.load(CastMedia(url, "audio/flac", "flac", "Time", null, null), 0) }
        assertTrue("${error.exceptionOrNull()}", "ERROR" in error.exceptionOrNull()?.message.orEmpty())
        renderer.close()
    }

    @Test
    fun saysWhyWhenTheReceiverCannotFetchTheTrack() {
        val renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device().port)
        val unreachable = CastMedia("http://127.0.0.1:9/none.flac", "audio/flac", "flac", "Time", null, null)
        val error = runCatching { renderer.load(unreachable, 0) }.exceptionOrNull()
        assertTrue("$error", error is IOException && "LOAD_FAILED" in error.message.orEmpty())
        renderer.close()
    }
}

/** Speaks the receiver's side of Cast v2 for one sender. */
private class FakeCastDevice(
    private val failsAsIdle: Boolean,
    private var silentStatusRequests: Int,
    private val ignoresLaunch: Boolean,
    private val dropsLaunchAfterStop: Boolean,
) {
    @Volatile
    private var hasApp = true

    @Volatile
    private var dropsNextLaunch = false
    private val server: SSLServerSocket
    val received = mutableListOf<String>()
    var connect = JSONObject()
    var fetchedType: String? = null
    var stopped: String? = null
    val port get() = server.localPort

    init {
        val keys = KeyStore.getInstance("PKCS12")
        val password = "fakecast".toCharArray()
        javaClass.getResourceAsStream("/fake-cast-device.p12").use { keys.load(it, password) }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        managers.init(keys, password)
        val tls = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        server = tls.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().let { thread(isDaemon = true) { runCatching { it.use(::talk) } } }
            }
        }
    }

    fun close() = server.close()

    private fun talk(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        while (true) {
            val bytes = ByteArray(input.readInt())
            input.readFully(bytes)
            val message = decodeCastMessage(bytes)
            val json = JSONObject(message.payload)
            val type = json.getString("type")
            if (type != "PING" && type != "GET_STATUS") synchronized(received) { received += type }
            val answer = answer(message, json) ?: continue
            val reply = encodeCastMessage(CastMessage(message.destination, message.source, message.namespace, answer))
            output.writeInt(reply.size)
            output.write(reply)
            output.flush()
        }
    }

    private fun answer(
        message: CastMessage,
        json: JSONObject,
    ): String? =
        when (json.getString("type")) {
            "CONNECT" -> {
                connect = json
                null
            }

            "PING" -> {
                "{\"type\":\"PONG\"}"
            }

            "STOP" -> {
                stopped = json.getString("sessionId")
                hasApp = false
                dropsNextLaunch = dropsLaunchAfterStop
                null
            }

            "LAUNCH" -> {
                check(received.first() == "CONNECT") { "LAUNCH before CONNECT" }
                launch(json)
            }

            "LOAD" -> {
                check(message.destination == "web-1") { "LOAD went to ${message.destination}" }
                check(silentStatusRequests == 0) { "LOAD before the receiver app answered" }
                val content = json.getJSONObject("media")
                val fetched = fetch(content.getString("contentId"), content.getString("contentType"))
                if (fetched && failsAsIdle) {
                    "{\"type\":\"MEDIA_STATUS\",\"requestId\":${json.getInt("requestId")}," +
                        "\"status\":[{\"mediaSessionId\":1,\"playerState\":\"IDLE\",\"idleReason\":\"ERROR\"}]}"
                } else if (fetched) {
                    status(json)
                } else {
                    "{\"type\":\"LOAD_FAILED\",\"requestId\":${json.getInt("requestId")}}"
                }
            }

            // A real receiver app is a web page that takes seconds to load, and stays silent until it has.
            "GET_STATUS" -> {
                if (message.destination == "receiver-0") {
                    receiverStatus(json)
                } else if (silentStatusRequests > 0) {
                    silentStatusRequests--
                    null
                } else {
                    status(json)
                }
            }

            else -> {
                null
            }
        }

    // As the receiver's media element does: a range request, and the type must match what LOAD declared.
    private fun fetch(
        url: String,
        type: String,
    ): Boolean =
        runCatching {
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Range", "bytes=0-")
                    .build()
            OkHttpClient().newCall(request).execute().use {
                fetchedType = it.header("Content-Type")
                it.isSuccessful && fetchedType == type && requireNotNull(it.body).bytes().isNotEmpty()
            }
        }.getOrDefault(false)

    // Still stopping the previous app, the TV drops one LAUNCH and reports no app.
    private fun launch(json: JSONObject): String? {
        if (dropsNextLaunch) {
            dropsNextLaunch = false
            return receiverStatus(json)
        }
        hasApp = true
        return if (ignoresLaunch) null else receiverStatus(json)
    }

    private fun receiverStatus(json: JSONObject): String {
        val app = "{\"appId\":\"CC1AD845\",\"transportId\":\"web-1\",\"sessionId\":\"s-1\"}"
        val status = if (hasApp) "{\"applications\":[$app]}" else "{}"
        return "{\"type\":\"RECEIVER_STATUS\",\"requestId\":${json.getInt("requestId")},\"status\":$status}"
    }

    private fun status(json: JSONObject) =
        "{\"type\":\"MEDIA_STATUS\",\"requestId\":${json.getInt("requestId")}," +
            "\"status\":[{\"mediaSessionId\":1,\"currentTime\":0.5,\"playerState\":\"PLAYING\"}]}"
}
