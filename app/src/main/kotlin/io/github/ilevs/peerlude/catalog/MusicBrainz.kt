package io.github.ilevs.peerlude.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

// MusicBrainz asks every client to name itself and a contact.
internal const val USER_AGENT = "Peerlude/0.1 ( https://github.com/ilevs/p2p-music )"
internal const val PAGE_SIZE = "25"
internal const val YEAR_LENGTH = 4
private const val ATTEMPTS = 5
private const val NAMESAKES_ASKED = "5"

/** An album: a MusicBrainz release group, or a store's album, whose id starts with the store: "deezer:"... */
data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val year: String,
    val cover: String = "",
)

/** Front cover, 250 px: the store's own, else the Cover Art Archive's. */
val Album.coverUrl: String get() = cover.ifEmpty { "https://coverartarchive.org/release-group/$id/front-250" }

/** Album search on musicbrainz.org: free, no account. Blocking. */
class MusicBrainz(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://musicbrainz.org/ws/2/".toHttpUrl(),
    private val retryDelayMs: Long = 1_500,
) {
    fun searchAlbums(query: String): List<Album> {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegment("release-group")
                .addQueryParameter("query", query)
                .addQueryParameter("limit", PAGE_SIZE)
                .addQueryParameter("fmt", "json")
                .build()
        return parseReleaseGroups(fetch(url))
    }

    /** The track names of the first release of the release group [id], in order. */
    fun tracks(id: String): List<String> {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegment("release")
                .addQueryParameter("release-group", id)
                .addQueryParameter("inc", "recordings")
                .addQueryParameter("limit", "1")
                .addQueryParameter("fmt", "json")
                .build()
        return parseReleaseTracks(fetch(url))
    }

    /** The MusicBrainz id of the artist named [name], spelled as given; null when none is. */
    fun artistId(name: String): String? {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegment("artist")
                .addQueryParameter("query", "artist:\"$name\"")
                .addQueryParameter("limit", NAMESAKES_ASKED)
                .addQueryParameter("fmt", "json")
                .build()
        return parseArtistId(fetch(url), name)
    }

    private fun fetch(url: HttpUrl): String {
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
        // MusicBrainz answers 503 to more than one request a second from an address, and at times
        // does not answer at all: the user saw a bare "timeout". Wait and retry.
        var failure = IOException("MusicBrainz: no attempts")
        for (attempt in 1..ATTEMPTS) {
            // Each wait is longer: three tries 1.5 s apart still ended in "HTTP 503" on a CI emulator.
            Thread.sleep(retryDelayMs * (attempt - 1))
            try {
                return get(request)
            } catch (e: IOException) {
                // Network errors such as "timeout" say nothing about where they came from.
                val named = e.message.orEmpty().startsWith("MusicBrainz")
                failure = if (named) e else IOException("MusicBrainz: ${e.message ?: e}", e)
            }
        }
        throw failure
    }

    private fun get(request: Request): String =
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("MusicBrainz: HTTP ${response.code}")
            checkNotNull(response.body).string()
        }
}

internal fun parseReleaseGroups(json: String): List<Album> {
    val groups = JSONObject(json).getJSONArray("release-groups")
    return (0 until groups.length()).map { i ->
        val group = groups.getJSONObject(i)
        val credits = group.optJSONArray("artist-credit") ?: JSONArray()
        val artist =
            (0 until credits.length()).joinToString("") { c ->
                val credit = credits.getJSONObject(c)
                credit.optString("name") + credit.optString("joinphrase")
            }
        Album(
            id = group.getString("id"),
            title = group.optString("title"),
            artist = artist,
            year = group.optString("first-release-date").take(YEAR_LENGTH),
        )
    }
}

internal fun parseReleaseTracks(json: String): List<String> {
    val release = JSONObject(json).getJSONArray("releases").optJSONObject(0) ?: return emptyList()
    val media = release.optJSONArray("media") ?: JSONArray()
    return (0 until media.length()).flatMap { m ->
        val tracks = media.getJSONObject(m).optJSONArray("tracks") ?: JSONArray()
        (0 until tracks.length()).map { tracks.getJSONObject(it).optString("title") }
    }
}

// The search ranks namesakes and near spellings too: only the artist named as asked counts.
internal fun parseArtistId(
    json: String,
    name: String,
): String? {
    val artists = JSONObject(json).optJSONArray("artists") ?: return null
    return (0 until artists.length())
        .map(artists::getJSONObject)
        .firstOrNull { normalize(it.optString("name")) == normalize(name) }
        ?.getString("id")
}
