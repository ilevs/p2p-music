package io.github.ilevs.peerlude.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * How many tracks of a fixed set, mainstream and underground from many countries, get lyrics from lrclib.net, and
 * synced ones. The track's length comes from Deezer or iTunes, as a file's would. Prints METRIC lines only.
 * A NetEase Cloud Music probe found nothing for any of them from the CI runners (2026-11-28) and was dropped.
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
                val lyrics = fromLrclib.getOrNull()
                println("TRACK $artist / $title: ${lyrics.kind()} ${lrclibMs}ms")
                lyrics to lrclibMs
            }
        val total = results.size
        val found = results.map { it.first }
        println("METRIC lyrics_tracks_measured=$total/${Tracks.size}")
        // Deezer and iTunes both refusing the CI runner is their outage, not a lyrics result.
        assumeTrue("No track lengths from Deezer or iTunes", total > 0)
        println("METRIC lyrics_synced_lrclib=${found.count { it?.synced == true }}/$total")
        println("METRIC lyrics_any_lrclib=${found.count { it != null }}/$total")
        val times = results.map { it.second }.sorted()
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
