package io.github.ilevs.peerlude.search

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

private const val MAX_RESULTS = "100"

// The open trackers torrents-csv counts seeds on; a bare hash would wait on the DHT alone for its peers.
private const val TRACKERS =
    "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce" +
        "&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce" +
        "&tr=udp%3A%2F%2Ftracker.torrent.eu.org%3A451%2Fannounce"

/**
 * torrents-csv.com: an open index of the torrents seen on open trackers, worldwide, with a JSON API. No account
 * and no Cloudflare check. All sections, so a film can show up next to albums; magnets only, no .torrent files.
 */
class TorrentsCsv(
    private val client: () -> OkHttpClient,
    private val apiUrl: HttpUrl = "https://torrents-csv.com/service/search".toHttpUrl(),
) : TorrentSource {
    override val name = "torrents-csv"

    override fun search(query: String): List<SearchResult> {
        val url =
            apiUrl
                .newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("size", MAX_RESULTS)
                .build()
        return client().newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("$name: HTTP ${response.code}")
            parseTorrentsCsvSearch(checkNotNull(response.body).string())
        }
    }

    override fun torrentFile(result: SearchResult): ByteArray = throw IOException("$name has magnets only")
}

internal fun parseTorrentsCsvSearch(json: String): List<SearchResult> {
    val torrents = JSONObject(json).optJSONArray("torrents") ?: return emptyList()
    return (0 until torrents.length()).map(torrents::getJSONObject).map { torrent ->
        val hash = torrent.getString("infohash")
        SearchResult(
            id = hash,
            title = torrent.optString("name"),
            category = "torrents-csv",
            sizeBytes = torrent.optLong("size_bytes"),
            seeds = torrent.optInt("seeders"),
            leeches = torrent.optInt("leechers"),
            magnet = "magnet:?xt=urn:btih:$hash$TRACKERS",
        )
    }
}
