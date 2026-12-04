package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.log2
import kotlin.random.Random

/**
 * How good the recommendations are, judged on real listeners' public histories (ListenBrainz, CC0). Each listener's
 * top 5 artists play the favorites the taste poll would give, the rest of the top 100 is hidden, and the test counts
 * how much of the hidden taste "For you" and ListenBrainz's similar artists find. Then the vibe plays 50 tracks to
 * that listener, who hears an artist of the history to the end and skips any other one in the first seconds.
 * The listeners are the top ones of artists from many countries and from the underground, not the chart's.
 * Needs REC_QUALITY=true. The methodology: docs in the PR that added it (rec_* and vibe_replay_* metrics).
 */
class RecQualityLiveTest {
    private val client = OkHttpClient.Builder().readTimeout(1, TimeUnit.MINUTES).build()
    private val deezer = DeezerArtists(client)
    private val musicBrainz = MusicBrainz(client)
    private val listenBrainz = ListenBrainz(client, musicBrainz)

    @Test(timeout = TIMEOUT_MS)
    fun findsTheListenersHiddenTaste() {
        assumeTrue("REC_QUALITY is not set", System.getenv("REC_QUALITY") == "true")
        // The vibe logs each learned skip: thousands of lines here.
        Logger.getLogger("peerlude").level = Level.WARNING
        val listeners = PANEL.flatMap(::topListeners).distinct()
        val popular = retry { deezer.chartArtists() }.map { it.name }
        println("REC ${listeners.size} listeners, ${popular.size} chart artists")
        val threads = Executors.newFixedThreadPool(THREADS)
        val judged =
            listeners
                .mapIndexed { i, user -> threads.submit<Judged?> { judge(i, user, popular) } }
                .mapNotNull { it.get() }
        threads.shutdown()
        report(judged)
        assertTrue("Only ${judged.size} listeners judged", judged.size >= MIN_LISTENERS)
    }

    @Test
    fun scoresHitsRecallAndNdcg() {
        val hidden = setOf("a", "b", "c").mapTo(HashSet(), ::normalize)
        assertEquals(Scores(hits = 0, recall = 0.0, ndcg = 0.0), score(listOf("x", "y"), hidden))
        // Both places hold hidden artists: everything found that two places could find.
        assertEquals(Scores(hits = 2, recall = 1.0, ndcg = 1.0), score(listOf("B", "a"), hidden))
        val late = score(listOf("x", "a"), hidden)
        assertEquals(0.5, late.recall, DELTA)
        assertEquals(1 / log2(3.0) / (1 + 1 / log2(3.0)), late.ndcg, DELTA)
    }

    private fun judge(
        index: Int,
        user: String,
        popular: List<String>,
    ): Judged? {
        val history = runCatching { topArtists(user) }.getOrDefault(emptyList())
        if (history.size < MIN_HISTORY) return null
        val favorites = history.take(FAVORITES)
        val names = favorites.map { it.first }
        val taste = history.mapTo(HashSet()) { normalize(it.first) }
        val hidden = history.drop(FAVORITES).mapTo(HashSet()) { normalize(it.first) }
        // "For you" as RecommendController finds it for the poll's favorites.
        val seeds = names.mapNotNull { retry { deezer.find(it) } }
        val forYou = recommend(seeds, seeds.associate { it.id to retry { deezer.related(it.id) } }).map { it.name }
        // The vibe's ListenBrainz artists, as VibeController asks them.
        val listenedWith =
            favorites.take(SEEDS_ASKED).flatMap { (_, id) ->
                id?.let { runCatching { listenBrainz.similarTo(it) }.getOrNull() }.orEmpty()
            }
        val similar = vibeArtists(Taste.Unfamiliar, names, { listenedWith }, { emptyList() })
        val artists = vibeArtists(null, names, { listenedWith + forYou.take(SHOWN) }, { popular })
        val plays = List(REPLAYS) { replay(artists, names, popular, taste, Random(it)) }
        val result =
            Judged(
                forYou = score(forYou.take(SHOWN), hidden),
                similar = score(similar.take(SHOWN), hidden),
                forYouShown = forYou.take(SHOWN).map(::normalize),
                likedFirst = plays.map { share(it.take(FIRST), taste) }.average(),
                likedLater = plays.map { share(it.drop(FIRST), taste) }.average(),
                discovery = plays.map { share(it, hidden) }.average(),
            )
        println("REC listener $index: ${history.size} artists, favorites $names; $result")
        return result
    }

    // The vibe's stream as VibeController plays it: TRACKS_PER_ARTIST tracks of each artist a search asks, the
    // artists taking turns, a new search when they run out; the listener judges each track.
    private fun replay(
        artists: List<String>,
        favorites: List<String>,
        popular: List<String>,
        taste: Set<String>,
        random: Random,
    ): List<String> {
        val liked = favorites.mapTo(HashSet(), ::normalize)
        val chart = popular.mapTo(HashSet(), ::normalize)
        val learning = VibeLearning()
        val played = mutableSetOf<Long>()
        var candidates = emptyList<VibeTrack>()
        var last: String? = null
        return List(TRACKS_PLAYED) {
            val track =
                nextTrack(candidates, played, last, null) ?: run {
                    val asked = learning.order(artists.shuffled(random), liked, chart, random).take(ARTISTS_ASKED)
                    candidates = asked.map(::tracksOf).interleaved()
                    checkNotNull(nextTrack(candidates, played, last, null))
                }
            played += track.id
            last = track.artist
            learning.started()
            if (normalize(track.artist) in taste) {
                learning.ended(track.artist)
            } else if (learning.skipped(track.artist, 0)) {
                candidates = candidates.without(track.artist)
            }
            track.artist
        }
    }

    // The top listeners of the artist named [name] on ListenBrainz.
    private fun topListeners(name: String): List<String> {
        val id = runCatching { musicBrainz.artistId(name) }.getOrNull()
        val listeners =
            id?.let { listenBrainz("stats/artist/$it/listeners?range=all_time") }?.optJSONArray("listeners")
        println("REC «$name»: ${listeners?.length()} listeners")
        return (0 until minOf(listeners?.length() ?: 0, LISTENERS_PER_ARTIST)).map {
            checkNotNull(listeners).getJSONObject(it).getString("user_name")
        }
    }

    // The [user]'s most listened artists, as (name, MusicBrainz id).
    private fun topArtists(user: String): List<Pair<String, String?>> {
        val artists = listenBrainz("stats/user/$user/artists?range=all_time&count=$HISTORY")?.optJSONArray("artists")
        return (0 until (artists?.length() ?: 0))
            .map { i ->
                val artist = checkNotNull(artists).getJSONObject(i)
                val id = artist.optString("artist_mbid").ifEmpty { artist.optJSONArray("artist_mbids")?.optString(0) }
                artist.getString("artist_name") to id?.ifEmpty { null }
            }.filter { it.first !in NOT_ARTISTS }
            .distinctBy { normalize(it.first) }
    }

    // A ListenBrainz answer's payload; null when it has none (204: no statistics yet). Waits out the rate limit.
    private fun listenBrainz(path: String): JSONObject? {
        val request =
            Request
                .Builder()
                .url("https://api.listenbrainz.org/1/$path")
                .header("User-Agent", USER_AGENT)
                .build()
        var attempt = 0
        while (true) {
            val (code, body) = client.newCall(request).execute().use { it.code to it.body?.string() }
            if (code != TOO_MANY || ++attempt == ATTEMPTS) {
                // A page instead of JSON (an overload) is no answer either.
                val json = body?.takeIf { code == OK }?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (json == null) println("REC ListenBrainz $path: HTTP $code ${body?.take(ERROR_TEXT)}")
                return json?.optJSONObject("payload")
            }
            Thread.sleep(RETRY_MS * attempt)
        }
    }

    // Deezer allows 50 requests in 5 s and answers more with an error.
    private fun <T> retry(call: () -> T): T {
        repeat(ATTEMPTS - 1) {
            try {
                return call()
            } catch (e: IOException) {
                println("REC retrying Deezer: ${e.message}")
                Thread.sleep(RETRY_MS)
            }
        }
        return call()
    }

    private fun report(judged: List<Judged>) {
        val metrics =
            mapOf(
                "rec_listeners" to judged.size.toDouble(),
                "rec_foryou_hit_rate_20" to judged.map { if (it.forYou.hits > 0) 1.0 else 0.0 }.average(),
                "rec_foryou_recall_20" to judged.map { it.forYou.recall }.average(),
                "rec_foryou_ndcg_20" to judged.map { it.forYou.ndcg }.average(),
                "rec_foryou_coverage" to judged.flatMap { it.forYouShown }.let { it.toSet().size.toDouble() / it.size },
                "rec_similar_hit_rate_20" to judged.map { if (it.similar.hits > 0) 1.0 else 0.0 }.average(),
                "rec_similar_recall_20" to judged.map { it.similar.recall }.average(),
                "rec_similar_ndcg_20" to judged.map { it.similar.ndcg }.average(),
                "vibe_replay_liked_share_first20" to judged.map { it.likedFirst }.average(),
                "vibe_replay_liked_share_later" to judged.map { it.likedLater }.average(),
                "vibe_replay_discovery_share" to judged.map { it.discovery }.average(),
            )
        metrics.forEach { (name, value) -> println("METRIC $name=${"%.3f".format(Locale.ROOT, value)}") }
    }
}

/** How many of the [hidden] artists the recommended [list] finds, and how high: hits, recall and NDCG. */
internal data class Scores(
    val hits: Int,
    val recall: Double,
    val ndcg: Double,
)

internal fun score(
    list: List<String>,
    hidden: Set<String>,
): Scores {
    val ranks = list.indices.filter { normalize(list[it]) in hidden }
    val gain = { rank: Int -> 1 / log2(rank + 2.0) }
    val best = minOf(list.size.coerceAtLeast(1), hidden.size)
    return Scores(
        hits = ranks.size,
        recall = if (best == 0) 0.0 else ranks.size.toDouble() / best,
        ndcg = if (best == 0) 0.0 else ranks.sumOf(gain) / (0 until best).sumOf(gain),
    )
}

private data class Judged(
    val forYou: Scores,
    val similar: Scores,
    val forYouShown: List<String>,
    val likedFirst: Double,
    val likedLater: Double,
    val discovery: Double,
)

// Not private: called from lambdas, and lint forbids synthetic accessors.
internal fun share(
    played: List<String>,
    artists: Set<String>,
) = played.count { normalize(it) in artists }.toDouble() / played.size

private fun tracksOf(artist: String) =
    List(TRACKS_PER_ARTIST) {
        val id = (artist.hashCode().toLong() shl Int.SIZE_BITS) + it
        VibeTrack(id, "$artist $it", artist, Album("deezer:$id", "$artist album", artist, "", ""))
    }

// Artists from many countries and from the underground, whose top listeners make the panel.
private val PANEL =
    listOf(
        "Radiohead",
        "Кино",
        "Björk",
        "Fela Kuti",
        "Caetano Veloso",
        "宇多田ヒカル",
        "Rammstein",
        "Stromae",
        "Bad Bunny",
        "Sigur Rós",
        "Молчат Дома",
        "Have a Nice Life",
        "Death Grips",
        "Burial",
        "Tinariwen",
        "Grouper",
        "Natalia Lafourcade",
        "BLACKPINK",
        "Duster",
        "Mdou Moctar",
    )

// Names listening histories give tracks without a real artist.
private val NOT_ARTISTS = setOf("<Unknown>", "Various Artists", "[unknown]")
private const val LISTENERS_PER_ARTIST = 2
private const val HISTORY = 100
private const val MIN_HISTORY = 30
private const val FAVORITES = 5

// As RecommendController shows "For you" and VibeController asks ListenBrainz.
private const val SHOWN = 20
private const val SEEDS_ASKED = 3

// What a Deezer search of an artist's name holds of that artist's own tracks, about (limit 30).
private const val TRACKS_PER_ARTIST = 20
private const val TRACKS_PLAYED = 50
private const val FIRST = 20
private const val REPLAYS = 5
private const val THREADS = 4
private const val MIN_LISTENERS = 10
private const val ATTEMPTS = 3
private const val RETRY_MS = 5_000L
private const val OK = 200
private const val TOO_MANY = 429
private const val ERROR_TEXT = 200
private const val DELTA = 1e-9
private const val TIMEOUT_MS = 25 * 60 * 1000L
