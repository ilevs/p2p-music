package io.github.ilevs.peerlude.cast

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

private const val MS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val MIN_SEEK_MS = 1_000L
private const val HMS_PARTS = 3
private const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
private const val ROKU_PORT = 8060

// "Play on Roku", the media player app every Roku has; it takes a URL over the open ECP protocol.
private const val ROKU_MEDIA_PLAYER = "15985"
internal const val WAIT_POLL_MS = 100L

/** What a TV is asked to play. */
data class CastMedia(
    val url: String,
    val mime: String,
    val extension: String,
    val title: String,
    val album: String?,
    val coverUrl: String?,
    /** Live video (the karaoke): no length, no seeking. */
    val isLive: Boolean = false,
)

/**
 * A TV or speaker that plays a URL. Calls block on the network, so they run on one background thread
 * in the order they were made.
 */
interface Renderer {
    val name: String

    /** The protocol, shown under the name: one TV can answer as several. */
    val kind: String
    val host: String

    fun load(
        media: CastMedia,
        positionMs: Long,
    )

    fun play()

    fun pause()

    fun seek(positionMs: Long)

    /** Where the TV is in the track, or null when it does not say. */
    fun positionMs(): Long?

    fun close()
}

/** A DLNA/UPnP media renderer: most smart TVs (Samsung, LG, Sony, Philips, Panasonic, Hisense) and AV receivers. */
class DlnaRenderer(
    override val name: String,
    override val host: String,
    private val controlUrl: String,
    private val http: OkHttpClient,
) : Renderer {
    override val kind = "DLNA"

    override fun load(
        media: CastMedia,
        positionMs: Long,
    ) {
        runCatching { action("Stop") }
        action(
            "SetAVTransportURI",
            "<CurrentURI>${xml(media.url)}</CurrentURI><CurrentURIMetaData>${xml(didl(media))}</CurrentURIMetaData>",
        )
        play()
        // Many TVs refuse a seek until the track plays; the position sync then catches the phone up instead.
        if (positionMs > MIN_SEEK_MS) runCatching { seek(positionMs) }
    }

    override fun play() {
        action("Play", "<Speed>1</Speed>")
    }

    override fun pause() {
        action("Pause")
    }

    override fun seek(positionMs: Long) {
        action("Seek", "<Unit>REL_TIME</Unit><Target>${formatHms(positionMs)}</Target>")
    }

    override fun positionMs(): Long? =
        Regex("<RelTime>([^<]*)</RelTime>")
            .find(action("GetPositionInfo"))
            ?.groupValues
            ?.get(1)
            ?.let(::parseHms)

    override fun close() {
        runCatching { action("Stop") }
    }

    private fun action(
        name: String,
        arguments: String = "",
    ): String {
        val body =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"" +
                " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
                "<u:$name xmlns:u=\"$AV_TRANSPORT\"><InstanceID>0</InstanceID>$arguments</u:$name>" +
                "</s:Body></s:Envelope>"
        val request =
            Request
                .Builder()
                .url(controlUrl)
                .header("SOAPACTION", "\"$AV_TRANSPORT#$name\"")
                .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("DLNA $name: HTTP ${response.code}")
            response.body?.string().orEmpty()
        }
    }
}

/** A Roku player or Roku TV, driven over ECP, its open LAN protocol. */
class RokuRenderer(
    override val name: String,
    override val host: String,
    private val http: OkHttpClient,
) : Renderer {
    override val kind = "Roku"
    private val base = "http://$host:$ROKU_PORT"

    override fun load(
        media: CastMedia,
        positionMs: Long,
    ) {
        val url =
            "$base/input/$ROKU_MEDIA_PLAYER"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("t", if (media.isLive) "v" else "a")
                .addQueryParameter("u", media.url)
                .apply {
                    if (media.isLive) {
                        addQueryParameter("videoname", media.title)
                        addQueryParameter("videoformat", "hls")
                    } else {
                        addQueryParameter("songname", media.title)
                        addQueryParameter("artistname", media.album.orEmpty())
                        addQueryParameter("songformat", media.extension)
                        addQueryParameter("albumarturl", media.coverUrl.orEmpty())
                    }
                }.build()
        post(url.toString())
    }

    // ECP has one play/pause key, so it is pressed only when the state differs.
    override fun play() {
        if (state() == "pause") post("$base/keypress/Play")
    }

    override fun pause() {
        if (state() == "play") post("$base/keypress/Play")
    }

    override fun seek(positionMs: Long) {
        // shortcut: ECP cannot seek to a position, so the phone follows the TV instead; add if Roku ever allows it.
    }

    override fun positionMs(): Long? =
        Regex("""<position>(\d+) ms</position>""")
            .find(mediaPlayer())
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()

    override fun close() {
        runCatching { pause() }
    }

    private fun state() = Regex("""<player[^>]*state="(\w+)"""").find(mediaPlayer())?.groupValues?.get(1)

    private fun mediaPlayer(): String =
        http.newCall(Request.Builder().url("$base/query/media-player").build()).execute().use {
            it.body?.string().orEmpty()
        }

    private fun post(url: String) {
        http
            .newCall(
                Request
                    .Builder()
                    .url(url)
                    .post(ByteArray(0).toRequestBody())
                    .build(),
            ).execute()
            .use {
                if (!it.isSuccessful) throw IOException("Roku: HTTP ${it.code}")
            }
    }
}

internal fun didl(media: CastMedia): String =
    "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"" +
        " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
        "<dc:title>${xml(
            media.title,
        )}</dc:title><upnp:class>${if (media.isLive) "object.item.videoItem" else "object.item.audioItem.musicTrack"}" +
        "</upnp:class>" +
        media.album?.let { "<upnp:album>${xml(it)}</upnp:album>" }.orEmpty() +
        media.coverUrl?.let { "<upnp:albumArtURI>${xml(it)}</upnp:albumArtURI>" }.orEmpty() +
        "<res protocolInfo=\"http-get:*:${media.mime}:DLNA.ORG_OP=01;DLNA.ORG_CI=0\">${xml(media.url)}</res>" +
        "</item></DIDL-Lite>"

internal fun xml(text: String): String =
    text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

internal fun formatHms(ms: Long): String {
    val seconds = ms / MS_PER_SECOND
    return "%d:%02d:%02d".format(
        seconds / SECONDS_PER_HOUR,
        seconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE,
        seconds % SECONDS_PER_MINUTE,
    )
}

/** `H:MM:SS` or `H:MM:SS.mmm` in milliseconds; null for `NOT_IMPLEMENTED` and the like. */
internal fun parseHms(text: String): Long? {
    val parts = text.substringBefore('.').split(':').mapNotNull { it.toLongOrNull() }
    val (hours, minutes, seconds) = parts.takeIf { it.size == HMS_PARTS } ?: return null
    return (hours * SECONDS_PER_HOUR + minutes * SECONDS_PER_MINUTE + seconds) * MS_PER_SECOND
}

/** Waits up to [ms] until [done], checking every tenth of a second. */
internal inline fun waitUntil(
    ms: Long,
    done: () -> Boolean,
) {
    val end = nowMs + ms
    while (!done() && nowMs < end) Thread.sleep(WAIT_POLL_MS)
}
