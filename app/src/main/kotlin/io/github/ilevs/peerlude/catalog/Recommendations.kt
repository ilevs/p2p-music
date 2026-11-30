package io.github.ilevs.peerlude.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private const val ARTISTS_PAGE = "30"

/** A Deezer artist. */
data class Artist(
    val id: Long,
    val name: String,
    val picture: String = "",
)

/**
 * Popular and similar artists on deezer.com: free, no key or account. Blocking.
 * The app asks from the user's own device, so Deezer's chart is the one of the user's country, not a fixed one.
 */
class DeezerArtists(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://api.deezer.com/".toHttpUrl(),
) {
    fun chartArtists(): List<Artist> = parseArtists(get("chart/0/artists"))

    /** The [artist]'s albums and EPs, singles left out: trackers rarely hold a single alone. */
    fun albums(artist: Artist): List<Album> = parseArtistAlbums(get("artist/${artist.id}/albums"), artist.name)

    fun related(artist: Long): List<Artist> = parseArtists(get("artist/$artist/related"))

    fun search(query: String): List<Artist> = parseArtists(get("search/artist", query))

    fun topTracks(artist: Long): List<VibeTrack> = parseTracks(get("artist/$artist/top"))

    fun chartTracks(): List<VibeTrack> = parseTracks(get("chart/0/tracks"))

    fun searchTracks(query: String): List<VibeTrack> = parseTracks(get("search", query))

    /** The track's tempo in beats per minute, 0 when Deezer does not know it. */
    fun bpm(track: Long): Int = JSONObject(get("track/$track")).optDouble("bpm", 0.0).toInt()

    /** The artist called [name], or null when Deezer has none by that name. */
    fun find(name: String): Artist? = search(name).firstOrNull { normalize(it.name) == normalize(name) }

    private fun get(
        path: String,
        query: String? = null,
    ): String {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegments(path)
                .addQueryParameter("limit", ARTISTS_PAGE)
                .apply { query?.let { addQueryParameter("q", it) } }
                .build()
        return getText(client, url, "Deezer")
    }
}

/** A track of the vibe stream and the catalog album that holds it. */
data class VibeTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: Album,
)

internal fun parseArtists(json: String): List<Artist> = deezerData(json).map { it.toArtist() }

internal fun parseTracks(json: String): List<VibeTrack> =
    deezerData(json).mapNotNull { track ->
        val album = track.optJSONObject("album") ?: return@mapNotNull null
        val artist = track.optJSONObject("artist")?.optString("name").orEmpty()
        VibeTrack(
            id = track.getLong("id"),
            title = track.optString("title"),
            artist = artist,
            album =
                Album(
                    id = "deezer:${album.getLong("id")}",
                    title = storeTitle(album.optString("title")),
                    artist = artist,
                    year = "",
                    cover = album.optString("cover_medium"),
                ),
        )
    }

internal fun deezerData(json: String): List<JSONObject> {
    val root = JSONObject(json)
    // Deezer answers its errors, such as too many requests, with HTTP 200.
    root.optJSONObject("error")?.let { throw IOException("Deezer: ${it.optString("message")}") }
    val data = root.getJSONArray("data")
    return (0 until data.length()).map(data::getJSONObject)
}

internal fun Artist.toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("picture", picture)

// Deezer names the photo "picture_medium", the saved form "picture".
internal fun JSONObject.toArtist(): Artist =
    Artist(getLong("id"), getString("name"), optString("picture_medium", optString("picture")))

internal fun artistsJson(artists: List<Artist>): String = JSONArray(artists.map { it.toJson() }).toString()

internal fun parseArtistList(json: String): List<Artist> {
    val array = JSONArray(json)
    return (0 until array.length()).map { array.getJSONObject(it).toArtist() }
}

/**
 * Artists like the [seeds], the most recommended first. Each seed's similar artists score by how high the seed
 * stands (the first seed, the user's newest like, counts most) and how high Deezer lists them for it; an artist that
 * several seeds point to adds up the points of each. The seeds themselves are left out.
 */
internal fun recommend(
    seeds: List<Artist>,
    related: Map<Long, List<Artist>>,
): List<Artist> {
    val known = seeds.map { it.id }.toSet()
    val score = LinkedHashMap<Long, Pair<Artist, Int>>()
    seeds.forEachIndexed { s, seed ->
        val similar = related[seed.id].orEmpty()
        similar.forEachIndexed { r, artist ->
            if (artist.id !in known) {
                val points = (seeds.size - s) * (similar.size - r)
                score[artist.id] = artist to (score[artist.id]?.second ?: 0) + points
            }
        }
    }
    return score.values.sortedByDescending { it.second }.map { it.first }
}

/** [list] with [similar] artists it does not have yet put right after [artist], as the taste poll shows them. */
internal fun expandAfter(
    list: List<Artist>,
    artist: Artist,
    similar: List<Artist>,
): List<Artist> {
    val ids = list.map { it.id }.toSet()
    val at = list.indexOfFirst { it.id == artist.id }
    val added = similar.filter { it.id !in ids }
    return if (at < 0) list + added else list.take(at + 1) + added + list.drop(at + 1)
}
