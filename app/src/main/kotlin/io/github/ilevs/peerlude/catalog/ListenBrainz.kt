package io.github.ilevs.peerlude.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

// The similar artists asked per seed; ListenBrainz picks the most similar ones.
private const val SIMILAR_ASKED = "10"

/**
 * Artists similar to another one by ListenBrainz's LB Radio: those its listeners play in the same sessions. Public
 * data with no account, international and strong on underground music (ilia, 2026-11-29), unlike Deezer's related
 * artists. Needs the artist's MusicBrainz id, from [musicBrainz].
 */
class ListenBrainz(
    private val client: OkHttpClient,
    private val musicBrainz: MusicBrainz,
    private val baseUrl: HttpUrl = "https://api.listenbrainz.org/1/".toHttpUrl(),
) {
    /** The names of artists similar to [artist]; none when MusicBrainz does not know it by that name. */
    fun similarArtists(artist: String): List<String> {
        val id = musicBrainz.artistId(artist) ?: return emptyList()
        val url =
            baseUrl
                .newBuilder()
                .addPathSegments("lb-radio/artist/$id")
                .addQueryParameter("mode", "easy")
                .addQueryParameter("max_similar_artists", SIMILAR_ASKED)
                .addQueryParameter("max_recordings_per_artist", "1")
                .addQueryParameter("pop_begin", "0")
                .addQueryParameter("pop_end", "100")
                .build()
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
        val json =
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("ListenBrainz: HTTP ${response.code}")
                checkNotNull(response.body).string()
            }
        return parseRadioArtists(json, id)
    }
}

/** LB Radio's answer, {artist id: [{similar_artist_name, ...}]}, as the artists' names, without the [seed]. */
internal fun parseRadioArtists(
    json: String,
    seed: String,
): List<String> {
    val byArtist = JSONObject(json)
    return byArtist
        .keys()
        .asSequence()
        .filter { it != seed }
        .mapNotNull { byArtist.getJSONArray(it).optJSONObject(0)?.optString("similar_artist_name") }
        .filter { it.isNotBlank() }
        .distinct()
        .toList()
}
