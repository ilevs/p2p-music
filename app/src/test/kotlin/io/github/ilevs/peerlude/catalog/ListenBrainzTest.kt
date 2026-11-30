package io.github.ilevs.peerlude.catalog

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

class ListenBrainzTest {
    @Test
    fun takesTheArtistNamedAsAskedNotANamesake() {
        val json =
            """
            {"artists":[{"id":"a1","name":"Radiohead Tribute"},{"id":"a2","name":"Radiohead"}]}
            """.trimIndent()
        assertEquals("a2", parseArtistId(json, "radiohead"))
        assertNull(parseArtistId("""{"artists":[]}""", "Radiohead"))
    }

    @Test
    fun readsTheRadiosArtistsWithoutTheSeed() {
        val json =
            """
            {"seed":[{"recording_mbid":"r0","similar_artist_mbid":"seed","similar_artist_name":"Radiohead"}],
             "b":[{"recording_mbid":"r1","similar_artist_mbid":"b","similar_artist_name":"Portishead",
                   "total_listen_count":10}],
             "c":[]}
            """.trimIndent()
        assertEquals(listOf("Portishead"), parseRadioArtists(json, "seed"))
    }

    @Test
    fun findsArtistsLikeAnArtistLive() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val client = OkHttpClient()
        var similar = emptyList<String>()
        val ms = measureTimeMillis { similar = ListenBrainz(client, MusicBrainz(client)).similarArtists("Radiohead") }
        println("METRIC listenbrainz_similar_ms=$ms")
        println("METRIC listenbrainz_similar_artists=${similar.size}")
        println("ListenBrainz: like Radiohead $similar")
        assertTrue("ListenBrainz named no artists like Radiohead", similar.isNotEmpty())
    }

    // shortcut: exploratory measurement of the radio's popularity mix, removed before merge.
    @Test
    fun explorePopularityMix() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val client = OkHttpClient()
        val mb = MusicBrainz(client)
        val seeds = listOf("Radiohead", "Кино", "Portishead", "Burial", "Daft Punk").mapNotNull { mb.artistId(it) }
        for ((mode, asked) in listOf("easy" to 10, "easy" to 40, "medium" to 40, "hard" to 40)) {
            val picked = mutableListOf<Pair<String, Long>>()
            val names = mutableListOf<String>()
            for (seed in seeds) {
                val url =
                    "https://api.listenbrainz.org/1/lb-radio/artist/$seed?mode=$mode&max_similar_artists=$asked" +
                        "&max_recordings_per_artist=1&pop_begin=0&pop_end=100"
                val json = fetch(client, url, null)
                val obj = runCatching { JSONObject(json) }.getOrElse { JSONObject() }
                if (obj.length() == 0) println("EXPLORE $mode answer: ${json.take(300)}")
                val artists =
                    obj
                        .keys()
                        .asSequence()
                        .filter { it != seed }
                        .mapNotNull { obj.optJSONArray(it)?.optJSONObject(0) }
                        .map { Triple(it.optString("similar_artist_mbid"), it.optString("similar_artist_name"), it) }
                        .toList()
                val least =
                    artists
                        .sortedBy { it.third.optLong("total_listen_count") }
                        .take(LEAST)
                names += least.map { it.second }
                picked += least.map { it.first to it.third.optLong("total_listen_count") }
            }
            val body = JSONObject().put("artist_mbids", JSONArray(picked.map { it.first })).toString()
            val answer = fetch(client, "https://api.listenbrainz.org/1/popularity/artist", body)
            val users =
                runCatching {
                    val arr = JSONArray(answer)
                    (0 until arr.length()).map { arr.getJSONObject(it).optLong("total_user_count", -1) }
                }.getOrElse {
                    println("EXPLORE popularity answer: ${answer.take(300)}")
                    emptyList()
                }.filter { it >= 0 }
                    .sorted()
            val listens = picked.map { it.second }.sorted()
            println("EXPLORE mode=$mode asked=$asked artists=${picked.size}")
            println("EXPLORE median_recording_listens=${listens.getOrNull(listens.size / 2)}")
            println("EXPLORE median_artist_users=${users.getOrNull(users.size / 2)} of ${users.size}")
            println("EXPLORE under_1k_users=${users.count { it < UNDERGROUND_USERS }}")
            println("EXPLORE names $mode $asked: $names")
        }
    }

    private fun fetch(
        client: OkHttpClient,
        url: String,
        body: String?,
    ): String {
        val builder = Request.Builder().url(url).header("User-Agent", USER_AGENT)
        if (body != null) builder.post(body.toRequestBody("application/json".toMediaType()))
        return runCatching { client.newCall(builder.build()).execute().use { checkNotNull(it.body).string() } }
            .getOrElse { it.toString() }
    }
}

private const val LEAST = 10
private const val UNDERGROUND_USERS = 1000
