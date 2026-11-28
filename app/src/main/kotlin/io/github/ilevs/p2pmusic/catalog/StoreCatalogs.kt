package io.github.ilevs.p2pmusic.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset

/** Album search on deezer.com: free, no key or account. Fresh releases appear there on the day they come out. */
class Deezer(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://api.deezer.com/".toHttpUrl(),
) {
    fun searchAlbums(query: String): List<Album> {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegments("search/album")
                .addQueryParameter("q", query)
                .addQueryParameter("limit", PAGE_SIZE)
                .build()
        return parseDeezerAlbums(getText(client, url, "Deezer"))
    }
}

/** Album search in the iTunes Store (Apple Music's catalog): free, no key or account. */
class ITunes(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://itunes.apple.com/".toHttpUrl(),
) {
    fun searchAlbums(query: String): List<Album> {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegment("search")
                .addQueryParameter("term", query)
                // The default US store listed 6 of 17 albums of the coverage set, missing most Russian ones.
                .addQueryParameter("country", "RU")
                .addQueryParameter("media", "music")
                .addQueryParameter("entity", "album")
                .addQueryParameter("limit", PAGE_SIZE)
                .build()
        return parseITunesAlbums(getText(client, url, "iTunes"))
    }
}

/**
 * Album search on discogs.com: no key or account, about 25 requests a minute. It knows the underground best
 * (13 of 14 albums of the 2026-11-29 underground set, against 6 on MusicBrainz).
 */
class Discogs(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://api.discogs.com/".toHttpUrl(),
) {
    fun searchAlbums(query: String): List<Album> {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegments("database/search")
                .addQueryParameter("q", query)
                .addQueryParameter("type", "master")
                .addQueryParameter("per_page", PAGE_SIZE)
                .build()
        return parseDiscogsAlbums(getText(client, url, "Discogs"))
    }
}

/** Album search on music.163.com (NetEase Cloud Music): no key or account; strong on Asian music. */
class NetEase(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://music.163.com/".toHttpUrl(),
) {
    fun searchAlbums(query: String): List<Album> {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegments("api/search/get")
                .addQueryParameter("s", query)
                .addQueryParameter("type", NETEASE_ALBUMS)
                .addQueryParameter("limit", PAGE_SIZE)
                .build()
        return parseNetEaseAlbums(getText(client, url, "NetEase"))
    }
}

private const val NETEASE_ALBUMS = "10"

// Discogs tells same-named artists apart as "Burial (2)".
private val ArtistNumber = Regex("""\s\(\d+\)$""")

internal fun parseDiscogsAlbums(json: String): List<Album> {
    val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
    return (0 until results.length()).map(results::getJSONObject).map { master ->
        // "Artist - Album"; the album's own name may hold " - " too.
        val parts = master.optString("title").split(" - ", limit = 2)
        val artist = parts[0]
        val title = parts.getOrElse(1) { artist }
        Album(
            id = "discogs:${master.getLong("id")}",
            title = storeTitle(title),
            artist = artist.replace(ArtistNumber, ""),
            year = master.optString("year"),
            cover = master.optString("cover_image"),
        )
    }
}

internal fun parseNetEaseAlbums(json: String): List<Album> {
    val albums = JSONObject(json).optJSONObject("result")?.optJSONArray("albums") ?: return emptyList()
    return (0 until albums.length()).map(albums::getJSONObject).map { album ->
        val published = album.optLong("publishTime")
        Album(
            id = "netease:${album.getLong("id")}",
            title = storeTitle(album.optString("name")),
            artist = album.optJSONObject("artist")?.optString("name").orEmpty(),
            year = if (published > 0) Instant.ofEpochMilli(published).atZone(ZoneOffset.UTC).year.toString() else "",
            // Android refuses plain http, which NetEase gives its covers.
            cover = album.optString("picUrl").replace("http://", "https://"),
        )
    }
}

/**
 * The albums of all catalogs in one list: the first of each, then the second of each, and so on, so one catalog's
 * tributes and compilations do not push another's album off the screen. An album that several have is shown once,
 * where the first of them stands.
 */
internal fun mergeAlbums(catalogs: List<List<Album>>): List<Album> =
    (0 until (catalogs.maxOfOrNull { it.size } ?: 0))
        .flatMap { i -> catalogs.mapNotNull { it.getOrNull(i) } }
        .groupBy { normalize(it.artist) + "|" + normalize(it.title) }
        // Deezer gives no year and iTunes may give a reissue's; the user tells albums apart by the first release's.
        .values
        .map { same ->
            val years = same.map { it.year }.filter(String::isNotEmpty)
            same[0].copy(year = years.minOrNull().orEmpty())
        }

internal fun parseDeezerAlbums(json: String): List<Album> {
    val root = JSONObject(json)
    // Deezer answers its errors, such as too many requests, with HTTP 200.
    root.optJSONObject("error")?.let { throw IOException("Deezer: ${it.optString("message")}") }
    val data = root.getJSONArray("data")
    return (0 until data.length()).map { i ->
        val album = data.getJSONObject(i)
        Album(
            id = "deezer:${album.getLong("id")}",
            title = storeTitle(album.optString("title")),
            artist = album.optJSONObject("artist")?.optString("name").orEmpty(),
            year = "",
            cover = album.optString("cover_medium"),
        )
    }
}

internal fun parseITunesAlbums(json: String): List<Album> {
    val results = JSONObject(json).getJSONArray("results")
    return (0 until results.length()).map { i ->
        val album = results.getJSONObject(i)
        Album(
            id = "itunes:${album.getLong("collectionId")}",
            title = storeTitle(album.optString("collectionName")),
            artist = album.optString("artistName"),
            year = album.optString("releaseDate").take(YEAR_LENGTH),
            cover = album.optString("artworkUrl100").replace("100x100", "250x250"),
        )
    }
}

// shortcut: also drops a trailing bracket that is part of the name itself; fine until such an album fails to play.
private val Edition = Regex("""(\s*(\([^()]*\)|\[[^\[\]]*]|\s-\s(EP|Single)))+$""")

/**
 * The album's name without the store's "(Remastered 2011)", "[Deluxe Edition]", " - EP" or " - Single":
 * tracker releases rarely carry them, and the release search looks for the name as it is.
 */
internal fun storeTitle(title: String): String = title.replace(Edition, "").ifEmpty { title }

internal fun getText(
    client: OkHttpClient,
    url: HttpUrl,
    name: String,
): String =
    try {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("$name: HTTP ${response.code}")
            checkNotNull(response.body).string()
        }
    } catch (e: IOException) {
        // Network errors such as "timeout" say nothing about where they came from.
        if (e.message.orEmpty().startsWith(name)) throw e
        throw IOException("$name: ${e.message ?: e}", e)
    }
