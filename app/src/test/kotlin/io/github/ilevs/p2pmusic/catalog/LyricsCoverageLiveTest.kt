package io.github.ilevs.p2pmusic.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * How many tracks of a fixed set, mainstream and underground from many countries, get lyrics, and synced ones,
 * from lrclib.net and from NetEase Cloud Music (a probe: not in the app). The track's length comes from Deezer or
 * iTunes, as a file's would. Prints METRIC lines only; live numbers are noisy.
 */
class LyricsCoverageLiveTest {
    private val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()

    @Test
    fun countsTheTracksWithLyrics() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val lrclib = LrcLib(client)
        val results =
            Tracks.mapNotNull { (artist, title) ->
                val durationMs = runCatching { durationMs(artist, title) }.getOrNull()
                if (durationMs == null) {
                    println("NO LENGTH: $artist / $title")
                    return@mapNotNull null
                }
                val start = System.nanoTime()
                val fromLrclib = runCatching { lrclib.find(artist, title, durationMs) }
                val lrclibMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                fromLrclib.exceptionOrNull()?.let { println("FAIL lrclib: $artist / $title: $it") }
                val fromNetease = runCatching { netease(artist, title, durationMs) }
                fromNetease.exceptionOrNull()?.let { println("FAIL netease: $artist / $title: $it") }
                val l = fromLrclib.getOrNull()
                val n = fromNetease.getOrNull()
                println("TRACK $artist / $title: lrclib=${l.kind()} netease=${n.kind()} ${lrclibMs}ms")
                Triple(l, n, lrclibMs)
            }
        val total = results.size
        val lrclibs = results.map { it.first }
        val neteases = results.map { it.second }
        println("METRIC lyrics_tracks_measured=$total/${Tracks.size}")
        println("METRIC lyrics_synced_lrclib=${lrclibs.count { it?.synced == true }}/$total")
        println("METRIC lyrics_any_lrclib=${lrclibs.count { it != null }}/$total")
        println("METRIC lyrics_synced_netease=${neteases.count { it?.synced == true }}/$total")
        println("METRIC lyrics_any_netease=${neteases.count { it != null }}/$total")
        val syncedBoth = results.count { it.first?.synced == true || it.second?.synced == true }
        println("METRIC lyrics_synced_both=$syncedBoth/$total")
        val times = results.map { it.third }.sorted()
        println("METRIC lyrics_lrclib_median_ms=${times[times.size / 2]}")
        println("METRIC lyrics_lrclib_max_ms=${times.last()}")
    }

    private fun Lyrics?.kind() =
        when {
            this == null -> "none"
            synced -> "synced"
            else -> "plain"
        }

    private fun get(url: HttpUrl): JSONObject {
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://music.163.com/")
                .build()
        return client.newCall(request).execute().use { JSONObject(checkNotNull(it.body).string()) }
    }

    private fun quoted(text: String) = "\"$text\""

    private fun durationMs(
        artist: String,
        title: String,
    ): Long? {
        val deezer =
            "https://api.deezer.com/search/track"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("q", "artist:${quoted(artist)} track:${quoted(title)}")
                .build()
        get(deezer).optJSONArray("data")?.optJSONObject(0)?.let { return it.getLong("duration") * 1_000 }
        val itunes =
            "https://itunes.apple.com/search"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("term", "$artist $title")
                .addQueryParameter("media", "music")
                .addQueryParameter("entity", "song")
                .addQueryParameter("limit", "1")
                .build()
        return get(itunes)
            .optJSONArray("results")
            ?.optJSONObject(0)
            ?.optLong("trackTimeMillis")
            ?.takeIf { it > 0 }
    }

    // shortcut: a probe of NetEase's open web API for the measurement; moves into the app if it adds coverage.
    private fun netease(
        artist: String,
        title: String,
        durationMs: Long,
    ): Lyrics? {
        val search =
            "https://music.163.com/api/search/get/web"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("s", "$artist $title")
                .addQueryParameter("type", "1")
                .addQueryParameter("limit", "10")
                .build()
        val song =
            get(search).optJSONObject("result")?.optJSONArray("songs")?.let { songs ->
                (0 until songs.length())
                    .map(songs::getJSONObject)
                    .filter { normalize(title) in normalize(it.optString("name")) }
                    .minByOrNull { abs(it.optLong("duration") - durationMs) }
            } ?: return null
        val lyric =
            "https://music.163.com/api/song/lyric"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("id", song.getLong("id").toString())
                .addQueryParameter("lv", "-1")
                .build()
        val lrc = get(lyric).optJSONObject("lrc")?.optString("lyric").orEmpty()
        val lines = parseLrc(lrc).filter { it.text.isNotBlank() }
        val sameLength = abs(song.optLong("duration") - durationMs) <= 3_000
        // NetEase marks a track it has no words for with one line such as "纯音乐，请欣赏".
        return Lyrics(lines, synced = sameLength).takeIf { lines.size > 1 }
    }

    private companion object {
        val Tracks =
            listOf(
                // Mainstream, English
                "Radiohead" to "Karma Police",
                "Pink Floyd" to "Time",
                "Massive Attack" to "Teardrop",
                "Daft Punk" to "Digital Love",
                "Billie Eilish" to "bad guy",
                "Kendrick Lamar" to "HUMBLE.",
                "Arctic Monkeys" to "Do I Wanna Know?",
                "Taylor Swift" to "Anti-Hero",
                // Russian and former USSR
                "Кино" to "Группа крови",
                "Земфира" to "Искала",
                "Сплин" to "Выхода нет",
                "Би-2" to "Полковнику никто не пишет",
                "Oxxxymiron" to "Где нас нет",
                "Слава КПСС" to "Чай вдвоём",
                "Монеточка" to "Каждый раз",
                "Okean Elzy" to "Обійми",
                // Other countries
                "Rosalía" to "MALAMENTE",
                "Bad Bunny" to "Tití Me Preguntó",
                "Stromae" to "Alors on danse",
                "Rammstein" to "Du hast",
                "Måneskin" to "ZITTI E BUONI",
                "Caetano Veloso" to "Sozinho",
                "Fela Kuti" to "Water No Get Enemy",
                "Burna Boy" to "Last Last",
                "YOASOBI" to "夜に駆ける",
                "Fujii Kaze" to "Shinunoga E-Wa",
                "BTS" to "Dynamite",
                "IU" to "Blueming",
                "A.R. Rahman" to "Jai Ho",
                "Sezen Aksu" to "Firuze",
                "Mohsen Namjoo" to "Shirin Jan",
                "Jay Chou" to "晴天",
                // Underground and indie
                "Burial" to "Archangel",
                "Molchat Doma" to "Судно (Борис Рыжий)",
                "Death Grips" to "Guillotine",
                "Have a Nice Life" to "Bloodhail",
                "Car Seat Headrest" to "Drunk Drivers/Killer Whales",
                "Grouper" to "Heavy Water/I'd Rather Be Sleeping",
                "Duster" to "Inside Out",
                "JPEGMAFIA" to "Baby I'm Bleeding",
                "Sematary" to "Hawaii",
                "Ploho" to "Куда уходит детство",
                "Буерак" to "Друзья по интересам",
                "Кровосток" to "Г.Ш.",
                "Perfume Genius" to "Slip Away",
                "Black Country, New Road" to "Sunglasses",
                "black midi" to "Ducter",
                "Sidney Gish" to "Sin Triangle",
                "Parannoul" to "Beautiful World",
                "Mitski" to "Washing Machine Heart",
            )
    }
}
