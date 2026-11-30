package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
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
        val variants =
            listOf("easy" to "0,100", "easy" to "0,50", "medium" to "0,100", "hard" to "0,100", "hard" to "0,50")
        for ((mode, pop) in variants) {
            val (begin, end) = pop.split(",")
            val users = mutableListOf<Long>()
            val names = mutableListOf<String>()
            for (seed in seeds) {
                val url =
                    "https://api.listenbrainz.org/1/lb-radio/artist/$seed?mode=$mode&max_similar_artists=10" +
                        "&max_recordings_per_artist=1&pop_begin=$begin&pop_end=$end"
                val json =
                    runCatching {
                        client
                            .newCall(okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT).build())
                            .execute()
                            .use { checkNotNull(it.body).string() }
                    }.getOrElse { "{}" }
                val obj = runCatching { org.json.JSONObject(json) }.getOrElse { org.json.JSONObject() }
                val ids = obj.keys().asSequence().filter { it != seed }.toList()
                names += parseRadioArtists(json, seed)
                if (ids.isEmpty()) continue
                val body =
                    org.json.JSONObject().put("artist_mbids", org.json.JSONArray(ids)).toString()
                val answer =
                    runCatching {
                        client
                            .newCall(
                                okhttp3.Request
                                    .Builder()
                                    .url("https://api.listenbrainz.org/1/popularity/artist")
                                    .header("User-Agent", USER_AGENT)
                                    .post(body.toRequestBody())
                                    .build(),
                            ).execute()
                            .use { checkNotNull(it.body).string() }
                    }.getOrElse { "[]" }
                println("explore pop answer head: ${answer.take(200)}")
                runCatching {
                    val arr = org.json.JSONArray(answer)
                    for (i in 0 until arr.length()) users += arr.getJSONObject(i).optLong("total_user_count", -1)
                }
            }
            val sorted = users.filter { it >= 0 }.sorted()
            val median = sorted.getOrNull(sorted.size / 2)
            val under1k = sorted.count { it < 1000 }
            println("EXPLORE mode=$mode pop=$pop artists=${names.size} median_users=$median")
            println("EXPLORE under_1k=$under1k/${sorted.size}")
            println("EXPLORE names $mode $pop: ${names.take(40)}")
        }
    }
}
