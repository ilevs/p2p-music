package io.github.ilevs.peerlude.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

// The similar artists asked per seed, most similar first; the least listened of them are kept.
private const val SIMILAR_ASKED = "40"
private const val SIMILAR_KEPT = 10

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
    /**
     * The names of artists similar to [artist], the least listened on ListenBrainz first, so the vibe reaches
     * underground music (ilia, 2026-11-29): the most similar ones are mostly famous. None when MusicBrainz does not
     * know the artist by that name.
     */
    fun similarArtists(artist: String): List<String> = musicBrainz.artistId(artist)?.let(::similarTo).orEmpty()

    /** [similarArtists] of the artist with MusicBrainz [id]. */
    internal fun similarTo(id: String): List<String> {
        val similar = radio(id)
        // Without listener counts any similar artists still do.
        val listeners = runCatching { listeners(similar.keys) }.getOrDefault(emptyMap())
        return similar.entries
            // An artist with no count is too little known to have one.
            .sortedBy { listeners[it.key] ?: 0 }
            .take(SIMILAR_KEPT)
            .map { it.value }
    }

    /** LB Radio's artists similar to the artist with MusicBrainz [id], as {id: name}. */
    internal fun radio(id: String): Map<String, String> {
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
        return parseRadioArtists(call(Request.Builder().url(url)), id)
    }

    /** How many ListenBrainz users listened to each artist by MusicBrainz [ids]. */
    internal fun listeners(ids: Collection<String>): Map<String, Long> {
        if (ids.isEmpty()) return emptyMap()
        val body = JSONObject().put("artist_mbids", JSONArray(ids)).toString()
        val url = baseUrl.newBuilder().addPathSegments("popularity/artist").build()
        return parseListeners(call(Request.Builder().url(url).post(body.toRequestBody(JSON))))
    }

    private fun call(request: Request.Builder): String =
        client.newCall(request.header("User-Agent", USER_AGENT).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("ListenBrainz: HTTP ${response.code}")
            checkNotNull(response.body).string()
        }
}

private val JSON = "application/json".toMediaType()

/** LB Radio's answer, {artist id: [{similar_artist_name, ...}]}, as {artist id: name}, without the [seed]. */
internal fun parseRadioArtists(
    json: String,
    seed: String,
): Map<String, String> {
    val byArtist = JSONObject(json)
    return byArtist
        .keys()
        .asSequence()
        .filter { it != seed }
        .mapNotNull { id ->
            byArtist
                .getJSONArray(id)
                .optJSONObject(0)
                ?.optString("similar_artist_name")
                ?.let { id to it }
        }.filter { it.second.isNotBlank() }
        .distinctBy { it.second }
        .toMap()
}

/** The popularity answer, [{artist_mbid, total_user_count, ...}], as {artist id: users}; unknown counts left out. */
internal fun parseListeners(json: String): Map<String, Long> {
    val artists = JSONArray(json)
    return (0 until artists.length())
        .map { artists.getJSONObject(it) }
        .filter { !it.isNull("total_user_count") }
        .associate { it.getString("artist_mbid") to it.getLong("total_user_count") }
}
